package firefly.model.job;

import firefly.constant.BuildStatus;

import jakarta.persistence.*;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.experimental.Accessors;

import java.time.LocalDateTime;

/**
 * 一个 Job 在一次执行里的状态。
 *
 * <p>时间都是 UTC，NULL 表示还没有发生。它们描述的是这个 Job 最近一次运行的那一轮尝试：重试时没有
 * 成功的 Job 清掉时间重新记，已经成功的保留原来的尝试和时间。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Entity
@Table(name = "job_build")
@Accessors(chain = true)
public class JobBuild {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "job_id")
    private Long jobID;

    @Column(name = "stage_build_id")
    private Long stageBuildID;

    @Enumerated(EnumType.STRING)
    @Column(name = "job_status")
    private BuildStatus jobStatus;

    @Column(name = "execution_attempt", nullable = false)
    private Integer executionAttempt = 0;

    /** Job 开始运行的时间：PENDING → RUNNING。处理被中断后重新运行时保留第一次的时间。 */
    @Column(name = "started_at")
    private LocalDateTime startedAt;

    /** Job 结束的时间：Job 终态消息被处理的时间，比 Plugin 真正结束晚两次 Kafka 投递。 */
    @Column(name = "finished_at")
    private LocalDateTime finishedAt;
}
