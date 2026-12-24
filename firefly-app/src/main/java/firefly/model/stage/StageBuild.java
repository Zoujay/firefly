package firefly.model.stage;

import firefly.constant.BuildStatus;

import jakarta.persistence.*;

import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.experimental.Accessors;

import java.time.LocalDateTime;

/**
 * 一个 Stage 在一次执行里的状态。
 *
 * <p>时间都是 UTC，NULL 表示还没有发生。它们描述的是这个 Stage 最近一次运行的那一轮尝试：重试时没有
 * 成功的 Stage 清掉时间重新记，已经成功的保留原来的尝试和时间。
 */
@Data
@NoArgsConstructor
@Entity
@Table(name = "stage_build")
@Accessors(chain = true)
public class StageBuild {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "pipeline_build_id")
    private Long pipelineBuildID = 0L;

    @Column(name = "stage_id")
    private Long stageID;

    @Enumerated(EnumType.STRING)
    @Column(name = "stage_status")
    private BuildStatus stageStatus;

    @Column(name = "execution_attempt", nullable = false)
    private Integer executionAttempt = 0;

    /** Stage RUNNING 消息被处理的时间。 */
    @Column(name = "started_at")
    private LocalDateTime startedAt;

    /** Stage 真正结束的时间：通常是最后一个在运行的 Job 有了结果的那一刻。 */
    @Column(name = "finished_at")
    private LocalDateTime finishedAt;
}
