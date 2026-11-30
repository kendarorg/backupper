package kbackup.common.client;

/**
 * Progress snapshot. Totals may be 0 while a phase (e.g. "scan", "inventory", "compare") has no meaningful count.
 * phase is one of: connect, scan, inventory, compare, plan, transfer, delete, finish.
 */
public record Progress(String phase, int filesDone, int filesTotal, long bytesDone, long bytesTotal, String currentFile) {}
