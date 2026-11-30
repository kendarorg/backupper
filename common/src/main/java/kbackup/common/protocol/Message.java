package kbackup.common.protocol;

/** A protocol message. Implementations are the records in {@link Messages}. */
public interface Message {
    MessageType type();
    void write(WireOut out);
}
