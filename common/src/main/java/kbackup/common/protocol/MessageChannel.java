package kbackup.common.protocol;

import kbackup.common.compress.Compressor;
import kbackup.common.compress.Compressors;
import kbackup.common.crypto.Encryption;
import kbackup.common.crypto.PlainEncryption;

import java.io.*;
import java.net.Socket;

/**
 * Framed message transport over a stream pair, used by clients and by the server.
 *
 * <p>Frame: {@code int bodyLength} + encrypt( {@code byte compressionId, byte messageType, payload} ).
 * The payload is compressed (see {@link #setCompressor}) when larger than {@link Protocol#COMPRESSION_THRESHOLD}
 * and the result is smaller. Receiving decodes any registered compression id.
 *
 * <p>Thread safety: {@link #send} is synchronized; {@link #receive} is synchronized too, so one reader and one
 * writer thread may use a channel concurrently. Setters should be called while the channel is quiet.
 */
public final class MessageChannel implements Closeable {
    private final DataInputStream in;
    private final DataOutputStream out;
    private final Closeable closer;
    private volatile Encryption encryption = PlainEncryption.INSTANCE;
    private volatile Compressor compressor = Compressors.ZIP;
    private final Object sendLock = new Object();
    private final Object recvLock = new Object();
    private volatile boolean closed;

    public MessageChannel(InputStream in, OutputStream out, Closeable closer) {
        this.in = new DataInputStream(new BufferedInputStream(in, 64 * 1024));
        this.out = new DataOutputStream(new BufferedOutputStream(out, 64 * 1024));
        this.closer = closer;
    }

    public static MessageChannel of(Socket socket) throws IOException {
        socket.setTcpNoDelay(true);
        return new MessageChannel(socket.getInputStream(), socket.getOutputStream(), socket);
    }

    public void setEncryption(Encryption e) { this.encryption = e == null ? PlainEncryption.INSTANCE : e; }

    /** Compressor used for sending; null disables compression. */
    public void setCompressor(Compressor c) { this.compressor = c; }

    public void send(Message m) throws IOException {
        WireOut w = new WireOut();
        m.write(w);
        byte[] payload = w.toByteArray();
        int compId = Compressors.NONE_ID;
        Compressor c = compressor;
        if (c != null && !(m instanceof Messages.FileBlock) && payload.length > Protocol.COMPRESSION_THRESHOLD) {
            byte[] z = c.compress(payload);
            if (z.length < payload.length) { payload = z; compId = c.id(); }
        }
        byte[] body = new byte[payload.length + 2];
        body[0] = (byte) compId;
        body[1] = (byte) m.type().id();
        System.arraycopy(payload, 0, body, 2, payload.length);
        byte[] enc = encryption.encrypt(body);
        if (enc.length > Protocol.MAX_FRAME) throw new ProtocolException("message too large: " + enc.length);
        synchronized (sendLock) {
            out.writeInt(enc.length);
            out.write(enc);
            out.flush();
        }
    }

    /** Blocks until a message arrives. Throws EOFException when the peer closed. */
    public Message receive() throws IOException {
        byte[] enc;
        synchronized (recvLock) {
            int len = in.readInt();
            if (len < 2 || len > Protocol.MAX_FRAME) throw new ProtocolException("bad frame length " + len);
            enc = new byte[len];
            in.readFully(enc);
        }
        byte[] body = encryption.decrypt(enc);
        if (body.length < 2) throw new ProtocolException("short frame");
        int compId = body[0] & 0xff;
        MessageType type = MessageType.fromId(body[1] & 0xff);
        if (compId == Compressors.NONE_ID) return Messages.read(type, body, 2);
        Compressor c = Compressors.byId(compId);
        if (c == null) throw new ProtocolException("unknown compression " + compId);
        byte[] raw = new byte[body.length - 2];
        System.arraycopy(body, 2, raw, 0, raw.length);
        return Messages.read(type, c.decompress(raw, Protocol.MAX_FRAME), 0);
    }

    /** Receives a message of the expected class; ErrorMessage becomes RemoteException, Cancelled becomes SessionAbortedException. */
    public <T extends Message> T expect(Class<T> cls) throws IOException {
        return cast(receive(), cls);
    }

    public static <T extends Message> T cast(Message m, Class<T> cls) throws IOException {
        if (cls.isInstance(m)) return cls.cast(m);
        if (m instanceof Messages.ErrorMessage e) throw new RemoteException(e.code(), e.message());
        if (m instanceof Messages.Cancelled c) throw new SessionAbortedException(c.reason());
        throw new ProtocolException("unexpected message " + m.type() + ", expected " + cls.getSimpleName());
    }

    public boolean isClosed() { return closed; }

    @Override public void close() {
        closed = true;
        try { closer.close(); } catch (IOException ignored) { }
    }
}
