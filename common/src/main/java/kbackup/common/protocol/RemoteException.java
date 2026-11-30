package kbackup.common.protocol;

/** The peer answered with an ErrorMessage. */
public class RemoteException extends ProtocolException {
    private final String code;
    public RemoteException(String code, String message) { super(code + ": " + message); this.code = code; }
    public String code() { return code; }
}
