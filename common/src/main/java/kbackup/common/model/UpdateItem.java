package kbackup.common.model;

/** One entry of the update list the client sends: a file it is going to upload. Action is never SKIP. */
public record UpdateItem(String path, Action action, long size, long createdMs, long modifiedMs) {}
