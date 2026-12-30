package io.github.watchmanla.read;

import java.io.IOException;

/** Where log entries come from. Files today; queues such as Kafka plug in here. */
public interface SourceReader extends AutoCloseable {
    /** @param finish treat what has been read so far as complete instead of waiting for more lines */
    Batch poll(boolean finish) throws IOException;

    @Override void close();
}
