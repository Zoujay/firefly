package firefly.query.dto;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

/** 库里的时间都是 UTC 的 LocalDateTime，响应里换成 Instant；NULL 仍然是 null。 */
final class UtcTimes {

    private UtcTimes() {
    }

    static Instant toInstant(LocalDateTime utc) {
        return utc == null ? null : utc.toInstant(ZoneOffset.UTC);
    }
}
