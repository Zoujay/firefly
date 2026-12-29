package firefly.query.dto;

import java.util.List;

/**
 * 最近几天里每天触发的执行数，按当前状态分开计数。
 *
 * @param utcOffsetMinutes 分天用的时区与 UTC 相差的分钟数，与请求相同
 * @param days 每天一项，最早的在前，最后一项是今天；没有执行的那天各项都是 0
 */
public record PipelineBuildStats(int utcOffsetMinutes, List<Day> days) {

    /**
     * 一天里触发的执行。触发时间（createdAt）在这一天的算这一天，用的是现在的状态，不是那一天结束时的。
     *
     * @param date 那一天的日期，形如 2026-12-23
     */
    public record Day(String date, long pending, long running, long success, long failure) {

    }
}
