package kbackup.common.protocol;

/** Message type ids (one byte on the wire). */
public enum MessageType {
    HELLO(1), ERROR(2), LOGIN(3), LOGIN_RESULT(4), SETTINGS(5), LIST_TARGETS(6), TARGET_LIST(7),
    SELECT_TARGET(8), TARGET_SELECTED(9), INVENTORY_REQUEST(10), INVENTORY_CHUNK(11), PLAN_CHUNK(12), PLAN_ACK(13),
    CANCEL(14), CANCELLED(15), FINISH(16), FINISH_ACK(17), PING(18), PONG(19),
    WORKER_HELLO(30), WORKER_READY(31), FILE_BEGIN(32), FILE_BLOCK(33), FILE_END(34), FILE_ABORT(35),
    FILE_RESULT(36), DOWNLOAD_REQUEST(37);

    private final int id;
    MessageType(int id) { this.id = id; }
    public int id() { return id; }

    public static MessageType fromId(int id) throws ProtocolException {
        for (MessageType t : values()) if (t.id == id) return t;
        throw new ProtocolException("unknown message type " + id);
    }
}
