package kbackup.common.client;

import java.io.IOException;

public class CancelledException extends IOException {
    public CancelledException() { super("cancelled"); }
}
