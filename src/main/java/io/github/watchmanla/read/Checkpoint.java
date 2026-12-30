package io.github.watchmanla.read;

/** How far one file has been read. {@code head} fingerprints its first bytes, since inode numbers get reused. */
public record Checkpoint(String fileKey, String instance, long offset, String head) {}
