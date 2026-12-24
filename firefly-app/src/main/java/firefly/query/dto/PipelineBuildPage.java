package firefly.query.dto;

import firefly.constant.BuildStatus;

import java.util.List;
import java.util.Map;

/**
 * 执行列表的一页，带着各个状态的数量。
 *
 * @param page 页码，从 1 开始；超出范围时 items 是空的，total 仍然是总数
 * @param total 符合全部筛选条件的执行数，等于 statusCounts 里所选状态（没有选状态时是全部状态）的和
 * @param statusCounts 符合除状态以外其余条件的执行，按当前状态计数；四个状态都在，按 RUNNING、PENDING、
 *     SUCCESS、FAILURE 的顺序
 */
public record PipelineBuildPage(
    List<BuildSummary> items,
    int page,
    int size,
    long total,
    Map<BuildStatus, Long> statusCounts) {

}
