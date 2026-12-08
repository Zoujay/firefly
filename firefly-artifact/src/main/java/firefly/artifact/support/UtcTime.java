package firefly.artifact.support;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;

/** 落库用的时间：UTC，截到微秒，与 DATETIME(6) 的精度一致，这样内存里的值和读回来的值相同。 */
public final class UtcTime {

    private UtcTime() {
    }

    public static LocalDateTime now(Clock clock) {
        return LocalDateTime.ofInstant(
            clock.instant().truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC);
    }
}
