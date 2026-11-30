package kbackup.common.protocol;

/** The server aborted the session (admin kill, timeout) or confirmed a cancel. */
public class SessionAbortedException extends ProtocolException {
    public SessionAbortedException(String message) { super(message); }
}
