package firefly.query.service;

import static org.junit.jupiter.api.Assertions.assertEquals;

import firefly.query.dto.PipelineBuildStats.Day;
import firefly.query.service.PipelineBuildQueryService.StatsWindow;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigInteger;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 按天统计的两个纯函数：时间范围按请求的时区从零点切开，查询结果排成每天一项。
 */
class PipelineBuildStatsTests {

    /**
     * 今天是 now 在那个时区里的日期；范围从第一天的零点到明天的零点，都换成 UTC。每个时区各取零点前的
     * 最后一微秒和零点本身。
     */
    @ParameterizedTest(name = "{0} at {1} min, {2} days")
    @CsvSource({
        // UTC
        "2026-12-22T23:59:59.999999Z,    0, 1, 2026-12-22, 2026-12-22T00:00, 2026-12-23T00:00",
        "2026-12-23T00:00:00Z,           0, 7, 2026-12-23, 2026-12-17T00:00, 2026-12-24T00:00",
        // 北京时间：本地零点是 UTC 的前一天 16:00
        "2026-12-22T15:59:59.999999Z,  480, 7, 2026-12-22, 2026-12-15T16:00, 2026-12-22T16:00",
        "2026-12-22T16:00:00Z,         480, 1, 2026-12-23, 2026-12-22T16:00, 2026-12-23T16:00",
        // UTC-5：本地零点是 UTC 的 05:00
        "2026-12-23T04:59:59.999999Z, -300, 7, 2026-12-22, 2026-12-16T05:00, 2026-12-23T05:00",
        "2026-12-23T05:00:00Z,        -300, 1, 2026-12-23, 2026-12-23T05:00, 2026-12-24T05:00",
        // 跨年，以及允许的两端
        "2027-01-01T00:30:00Z,           0, 7, 2027-01-01, 2026-12-26T00:00, 2027-01-02T00:00",
        "2026-12-22T10:00:00Z,         840, 1, 2026-12-23, 2026-12-22T10:00, 2026-12-23T10:00",
        "2026-12-23T11:59:59Z,        -720, 1, 2026-12-22, 2026-12-22T12:00, 2026-12-23T12:00"
    })
    void theWindowRunsFromTheFirstLocalMidnightToTheNextOne(
        String now,
        int utcOffsetMinutes,
        int days,
        String today,
        String fromUtc,
        String toUtc) {
        assertEquals(
            new StatsWindow(
                LocalDate.parse(today), LocalDateTime.parse(fromUtc), LocalDateTime.parse(toUtc)),
            PipelineBuildQueryService.window(Instant.parse(now), days, utcOffsetMinutes));
    }

    /** 每天一项，最早的在前，最后一项是今天；没有的天和状态是 0，同一天的几个状态各自计数。 */
    @Test
    void everyDayOfTheWindowHasAnEntry() {
        List<Object[]> rows =
            List.of(
                row("2026-12-21", "SUCCESS", 3L),
                row("2026-12-21", "FAILURE", 1L),
                row("2026-12-17", "PENDING", 2L),
                row("2026-12-23", "RUNNING", 4L),
                row("2026-12-23", "SUCCESS", 5L));

        List<Day> days = PipelineBuildQueryService.bucket(rows, LocalDate.parse("2026-12-23"), 7);

        assertEquals(
            List.of(
                new Day("2026-12-17", 2, 0, 0, 0),
                new Day("2026-12-18", 0, 0, 0, 0),
                new Day("2026-12-19", 0, 0, 0, 0),
                new Day("2026-12-20", 0, 0, 0, 0),
                new Day("2026-12-21", 0, 0, 3, 1),
                new Day("2026-12-22", 0, 0, 0, 0),
                new Day("2026-12-23", 0, 4, 5, 0)),
            days);
    }

    /** 范围以外的行和认不出的状态不算；数量可以是任何一种数字类型。 */
    @Test
    void rowsOutsideTheWindowAreIgnored() {
        List<Object[]> rows =
            List.of(
                row("2026-12-16", "SUCCESS", 9L),
                row("2026-12-24", "PENDING", 9L),
                row("2026-12-20", "CANCELED", 9L),
                row("2026-12-20", "FAILURE", BigInteger.valueOf(6)),
                row("2026-12-22", "PENDING", 7));

        List<Day> days = PipelineBuildQueryService.bucket(rows, LocalDate.parse("2026-12-23"), 7);

        assertEquals(7, days.size());
        assertEquals("2026-12-17", days.getFirst().date());
        assertEquals("2026-12-23", days.getLast().date());
        assertEquals(new Day("2026-12-20", 0, 0, 0, 6), days.get(3));
        assertEquals(new Day("2026-12-22", 7, 0, 0, 0), days.get(5));
        long total =
            days.stream()
                .mapToLong(day -> day.pending() + day.running() + day.success() + day.failure())
                .sum();
        assertEquals(13, total);
    }

    /** 只看今天：一项，没有执行时各项都是 0。 */
    @Test
    void aWindowOfOneDayIsToday() {
        assertEquals(
            List.of(new Day("2026-12-23", 0, 0, 0, 0)),
            PipelineBuildQueryService.bucket(List.of(), LocalDate.parse("2026-12-23"), 1));
        assertEquals(
            List.of(new Day("2026-12-23", 0, 1, 0, 0)),
            PipelineBuildQueryService.bucket(
                List.of(row("2026-12-22", "SUCCESS", 2L), row("2026-12-23", "RUNNING", 1L)),
                LocalDate.parse("2026-12-23"),
                1));
    }

    private static Object[] row(String localDay, String status, Number count) {
        return new Object[] {localDay, status, count};
    }
}
