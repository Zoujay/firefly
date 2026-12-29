package firefly.query.controller;

import firefly.constant.BuildStatus;
import firefly.query.dto.PipelineBuildDetail;
import firefly.query.dto.PipelineBuildPage;
import firefly.query.dto.PipelineBuildStats;
import firefly.query.service.PipelineBuildQueryService;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 执行的只读接口，给控制台用：列表、详情和按天的统计。执行和重试仍然走原来的接口。
 *
 * <p>参数格式和取值范围不对时是 Spring 默认的 400；业务错误是 {code, message, timestamp}。
 */
@RestController
public class PipelineBuildQueryController {

    private final PipelineBuildQueryService queryService;

    public PipelineBuildQueryController(PipelineBuildQueryService queryService) {
        this.queryService = queryService;
    }

    /**
     * 执行列表，新的在前（按 ID 倒序，也就是触发的先后），带着各个状态的数量。
     *
     * <p>筛选条件都可以不给，给了的要同时满足：
     *
     * <ul>
     *   <li>pipelineId：一条流水线的执行。不存在的流水线得到空列表，不是 404。
     *   <li>status：一个或几个状态，用逗号分隔，例如 {@code status=RUNNING,PENDING}。空值（{@code status=}）
     *       不算筛选条件。
     *   <li>repositoryId 和 artifactName：用过这个制品的执行，制品名区分大小写。两个要一起给，只给一个时返回
     *       400 PIPELINE_QUERY_INVALID；空白等于没有给。<b>只看用过这个制品的最近 1000 次执行</b>（按执行
     *       ID），total 和 statusCounts 也只在这 1000 次里计数。
     * </ul>
     *
     * <p>statusCounts 不受 status 的影响（其余条件照样生效），四个状态都在；total 是其中所选状态的和，
     * 没有选状态时是四个状态的和。页码超出范围时 items 是空的，total 仍然是总数。
     */
    @GetMapping("/pipeline-builds")
    public PipelineBuildPage list(
        @RequestParam(required = false) Long pipelineId,
        @RequestParam(required = false) List<BuildStatus> status,
        @RequestParam(required = false) String repositoryId,
        @RequestParam(required = false) String artifactName,
        @RequestParam(defaultValue = "1") @Min(1) int page,
        @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return queryService.list(pipelineId, status, repositoryId, artifactName, page, size);
    }

    /**
     * 最近 days 天里每天触发的执行数，按现在的状态分开计数，最后一天是今天。
     *
     * <p>按触发时间分天，一天从 UTC 加上 utcOffsetMinutes 分钟的那个时区的零点开始；控制台按北京时间分天，
     * 传 480。没有触发时间的旧执行不计数。
     */
    @GetMapping("/pipeline-builds/stats")
    public PipelineBuildStats stats(
        @RequestParam(defaultValue = "7") @Min(1) @Max(31) int days,
        @RequestParam(defaultValue = "0") @Min(-720) @Max(840) int utcOffsetMinutes) {
        return queryService.stats(days, utcOffsetMinutes);
    }

    /**
     * 一次执行的详情：概要的全部字段，加上各个 Stage 和 Job 的状态、尝试和时间，以及部署记录（没有部署
     * Job 时是空数组）。执行不存在时返回 404 PIPELINE_BUILD_NOT_FOUND。
     */
    @GetMapping("/pipeline-builds/{pipelineBuildID}")
    public PipelineBuildDetail get(@PathVariable Long pipelineBuildID) {
        return queryService.get(pipelineBuildID);
    }
}
