package io.github.watchmanla.read;

import io.github.watchmanla.parse.LineFormat;
import io.github.watchmanla.store.Rows.SourceRow;
import io.github.watchmanla.store.Rows.SourceType;
import java.io.IOException;
import java.util.List;

public final class Sources {
    public static SourceReader open(SourceRow s, List<Checkpoint> checkpoints, boolean skipExisting) throws IOException {
        LineFormat format = LineFormat.of(s.format());
        return s.type() == SourceType.KAFKA
                ? new KafkaReader(s.brokers(), s.path(), s.settingsFile(), format, checkpoints, skipExisting)
                : new FileReader(s.path(), format, checkpoints, skipExisting);
    }

    private Sources() {}
}
