package kbackup.common.client;

import kbackup.common.crypto.Encryption;
import kbackup.common.crypto.PlainEncryption;

import javax.net.SocketFactory;

/** Connection settings for a client run. Fluent setters; all connections of a run share this config. */
public final class ClientConfig {
    public String host = "localhost";
    public int port = kbackup.common.protocol.Protocol.DEFAULT_PORT;
    public String user;
    public String password;
    public String deviceId;
    /** Software name/version announced in Hello. */
    public String software = "kbackup-client";
    /** Client-side parallelism; effective = min(this, server limit). */
    public int parallelism = 4;
    public Encryption encryption = PlainEncryption.INSTANCE;
    public SocketFactory socketFactory = SocketFactory.getDefault();
    public int connectTimeoutMs = 15_000;
    /** Read timeout on worker connections. */
    public int workerReadTimeoutMs = 5 * 60_000;
    /** Interval for keep-alive pings on the control connection. */
    public int pingIntervalMs = 30_000;
    /** The server is considered dead when no message of any kind arrived on the control connection for this long. */
    public int serverDeadMs = 3 * 60_000;

    public ClientConfig server(String host, int port) { this.host = host; this.port = port; return this; }
    public ClientConfig credentials(String user, String password, String deviceId) {
        this.user = user; this.password = password; this.deviceId = deviceId; return this;
    }
    public ClientConfig parallelism(int p) { this.parallelism = p; return this; }
}
