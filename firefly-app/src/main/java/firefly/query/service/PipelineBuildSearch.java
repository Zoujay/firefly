package firefly.query.service;

import firefly.constant.BuildStatus;
import firefly.model.pipeline.PipelineBuild;

import jakarta.persistence.EntityManager;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Set;

/**
 * 执行列表的两条查询，只查 pipeline_build 一张表。
 *
 * <p>用 Criteria API 拼语句，只写出真正给了的条件：不用 {@code (:x is null or ...)} 这种写法，也不用占位的
 * 列表。每种条件组合因此都是一条普通的语句，能用上对应的索引：流水线用 idx_pipeline_id，状态用
 * idx_pipeline_build_status，两个都有时用 idx_pipeline_build_pipeline_status。
 */
@Component
public class PipelineBuildSearch {

    private final EntityManager entityManager;

    public PipelineBuildSearch(EntityManager entityManager) {
        this.entityManager = entityManager;
    }

    /**
     * 筛选条件，给了的用 AND 连接；null 或者空集合表示不按这一项筛选。
     *
     * @param buildIds 只看这些执行，例如用过某个制品的那些
     */
    public record BuildFilter(Long pipelineId, Set<BuildStatus> statuses, Set<Long> buildIds) {

        /** 去掉状态条件，其余不变：状态计数不受状态筛选的影响。 */
        public BuildFilter withoutStatuses() {
            return new BuildFilter(pipelineId, null, buildIds);
        }
    }

    /** 一页执行，新的在前（按 ID 倒序）。page 从 1 开始。 */
    public List<PipelineBuild> page(BuildFilter filter, int page, int size) {
        CriteriaBuilder builder = entityManager.getCriteriaBuilder();
        CriteriaQuery<PipelineBuild> query = builder.createQuery(PipelineBuild.class);
        Root<PipelineBuild> build = query.from(PipelineBuild.class);
        query
            .select(build)
            .where(predicates(builder, build, filter))
            .orderBy(builder.desc(build.get("id")));
        return entityManager
            .createQuery(query)
            .setFirstResult(Math.toIntExact((long) (page - 1) * size))
            .setMaxResults(size)
            .getResultList();
    }

    /** 符合条件的执行按当前状态计数，四个状态都在，没有的是 0。 */
    public EnumMap<BuildStatus, Long> countByStatus(BuildFilter filter) {
        CriteriaBuilder builder = entityManager.getCriteriaBuilder();
        CriteriaQuery<Object[]> query = builder.createQuery(Object[].class);
        Root<PipelineBuild> build = query.from(PipelineBuild.class);
        Path<BuildStatus> status = build.get("pipelineStatus");
        query
            .multiselect(status, builder.count(build))
            .where(predicates(builder, build, filter))
            .groupBy(status);

        EnumMap<BuildStatus, Long> counts = new EnumMap<>(BuildStatus.class);
        for (BuildStatus each : BuildStatus.values()) {
            counts.put(each, 0L);
        }
        for (Object[] row : entityManager.createQuery(query).getResultList()) {
            counts.put((BuildStatus) row[0], (Long) row[1]);
        }
        return counts;
    }

    private static Predicate[] predicates(
        CriteriaBuilder builder, Root<PipelineBuild> build, BuildFilter filter) {
        List<Predicate> predicates = new ArrayList<>();
        if (filter.pipelineId() != null) {
            predicates.add(builder.equal(build.get("pipelineID"), filter.pipelineId()));
        }
        if (filter.statuses() != null && !filter.statuses().isEmpty()) {
            predicates.add(build.get("pipelineStatus").in(filter.statuses()));
        }
        if (filter.buildIds() != null && !filter.buildIds().isEmpty()) {
            predicates.add(build.get("id").in(filter.buildIds()));
        }
        return predicates.toArray(new Predicate[0]);
    }
}
