package kbackup.common.protocol;

import java.io.IOException;

/** Protocol violation or error reported by the peer. */
public class ProtocolException extends IOException {
    public ProtocolException(String message) { super(message); }
}
