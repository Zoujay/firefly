package firefly.model.pipeline;

import firefly.constant.BuildStatus;

import jakarta.persistence.*;

import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.experimental.Accessors;

import java.time.LocalDateTime;

/**
 * 一次执行（构建）。
 *
 * <p>时间都是 UTC，NULL 表示还没有发生；v6 之前的执行只有能从触发记录补上的 createdAt。startedAt 和
 * finishedAt 描述的是当前这一轮尝试，重试时重新记。
 */
@Data
@NoArgsConstructor
@Entity
@Table(name = "pipeline_build")
@Accessors(chain = true)
public class PipelineBuild {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "pipeline_id")
    private Long pipelineID;

    @Enumerated(EnumType.STRING)
    @Column(name = "pipeline_status")
    private BuildStatus pipelineStatus;

    @Column(name = "execution_attempt", nullable = false)
    private Integer executionAttempt = 0;

    /** 触发时间：建单事务里写入，重试不变。 */
    @Column(name = "created_at")
    private LocalDateTime createdAt;

    /** 当前这一轮开始运行的时间：第 0 次是第一条 Pipeline RUNNING 消息被处理的时间，重试是认领的时间。 */
    @Column(name = "started_at")
    private LocalDateTime startedAt;

    /** 当前这一轮结束的时间：Pipeline 终态消息被处理的时间。 */
    @Column(name = "finished_at")
    private LocalDateTime finishedAt;
}
