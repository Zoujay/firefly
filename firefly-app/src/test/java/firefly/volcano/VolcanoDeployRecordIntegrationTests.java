package firefly.volcano;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import firefly.bean.dto.JobBuildContext;
import firefly.constant.BuildStatus;
import firefly.volcano.bootstrap.OutputSanitizer;
import firefly.volcano.dao.VolcanoDeployConfigDao;
import firefly.volcano.model.DeployPhase;
import firefly.volcano.model.VolcanoDeployBuildEntity;
import firefly.volcano.model.VolcanoDeployConfigEntity;
import firefly.volcano.plugin.VolcanoDeployPluginBuild;
import firefly.volcano.service.DeployOutcome;
import firefly.volcano.service.VolcanoDeployRecordService;
import firefly.volcano.support.VolcanoDeployIntegrationTestSupport;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 部署记录的条件更新，在真实的 MySQL 上：每个转换只在它要求的 phase 下生效，Runner 一侧和框架
 * 一侧的写入互不覆盖。
 */
class VolcanoDeployRecordIntegrationTests extends VolcanoDeployIntegrationTestSupport {

    private static final DeployOutcome SUCCESS =
        DeployOutcome.builder().result(BuildStatus.SUCCESS).exitCode(0).commandOutput("ok").build();

    @Autowired
    private VolcanoDeployRecordService recordService;

    @Autowired
    private VolcanoDeployPluginBuild pluginBuild;

    @Autowired
    private VolcanoDeployConfigDao configDao;

    @Autowired
    private TransactionTemplate transactionTemplate;

    private Long jobBuildId;
    private Long id;

    @BeforeEach
    void insertAPendingRecord() {
        jobBuildId = ThreadLocalRandom.current().nextLong(1_000_000L, Long.MAX_VALUE);
        Long configId =
            configDao
                .save(
                    new VolcanoDeployConfigEntity()
                        .setJobConfigId(jobBuildId)
                        .setInstanceId(INSTANCE_ID)
                        .setAppName("order-service")
                        .setRunAs("root")
                        .setTimeoutSeconds(300)
                        .setDeployScript("echo ok")
                        .setCreatedAt(LocalDateTime.parse("2026-12-17T08:10:00")))
                .getId();
        JobBuildContext context = new JobBuildContext();
        context
            .setPluginID(configId)
            .setJobBuildID(jobBuildId)
            .setPipelineBuildID(jobBuildId)
            .setExecutionAttempt(0);
        id = pluginBuild.savePluginBuild(context);
    }

    @Test
    void walksThroughThePhases() {
        assertEquals(DeployPhase.PENDING, build().getPhase());

        assertTrue(recordService.claim(id, "firefly-" + id, "release-1"));
        VolcanoDeployBuildEntity claimed = build();
        assertEquals(DeployPhase.DISPATCHING, claimed.getPhase());
        assertEquals("firefly-" + id, claimed.getInvocationName());
        assertEquals("release-1", claimed.getReleaseId());
        assertNotNull(claimed.getDispatchStartedAt());

        assertTrue(recordService.markInvoked(id, "ivk-1", "req-1"));
        VolcanoDeployBuildEntity invoked = build();
        assertEquals(DeployPhase.INVOKED, invoked.getPhase());
        assertEquals("ivk-1", invoked.getInvocationId());
        assertEquals("req-1", invoked.getProviderRequestId());
        assertEquals(claimed.getDispatchStartedAt(), invoked.getDispatchStartedAt());

        assertTrue(recordService.finish(id, DeployPhase.INVOKED, SUCCESS));
        VolcanoDeployBuildEntity finished = build();
        assertEquals(DeployPhase.FINISHED, finished.getPhase());
        assertEquals("SUCCESS", finished.getResult());
        assertEquals(0, finished.getExitCode());
        assertEquals("ok", finished.getCommandOutput());
        assertEquals("req-1", finished.getProviderRequestId(), "null keeps the recorded value");
        assertNotNull(finished.getFinishedAt());
        assertEquals(INSTANCE_ID, recordService.load(id).config().getInstanceId());
    }

    /** 两次执行同时认领：恰好一次成功，记录上是它的作业名称。 */
    @Test
    void onlyOneOfTwoConcurrentClaimsSucceeds() throws Exception {
        for (int round = 0; round < 10; round++) {
            insertAPendingRecord();
            Long deployBuildId = id;
            CyclicBarrier start = new CyclicBarrier(2);
            List<Callable<Boolean>> claims = new ArrayList<>();
            for (int run = 0; run < 2; run++) {
                String name = "firefly-" + deployBuildId + "-" + run;
                claims.add(
                    () -> {
                        start.await();
                        return recordService.claim(deployBuildId, name, "release-" + name);
                    });
            }

            List<Boolean> results = new ArrayList<>();
            try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
                for (Future<Boolean> future : executor.invokeAll(claims)) {
                    results.add(future.get());
                }
            }

            assertEquals(1, results.stream().filter(Boolean::booleanValue).count());
            assertEquals(
                "firefly-" + deployBuildId + "-" + results.indexOf(true),
                build().getInvocationName());
        }
    }

    /** 每个转换只在它要求的 phase 下更新到行；其他时候返回 false，记录不变。 */
    @ParameterizedTest
    @EnumSource(DeployPhase.class)
    void everyTransitionRequiresItsPhase(DeployPhase phase) {
        setPhase(phase);
        VolcanoDeployBuildEntity before = build();

        if (phase != DeployPhase.PENDING) {
            assertFalse(recordService.claim(id, "firefly-other-" + id, "release-2"));
        }
        if (phase != DeployPhase.DISPATCHING) {
            assertFalse(recordService.markInvoked(id, "ivk-2", "req-2"));
        }
        for (DeployPhase expected : DeployPhase.values()) {
            if (expected != phase) {
                assertFalse(recordService.finish(id, expected, SUCCESS));
            }
        }
        if (phase != DeployPhase.FINISHED) {
            assertFalse(recordService.fillInvocationId(id, "ivk-2"));
        }

        assertEquals(before, build());
    }

    /** 结论写下之后不能再改；只有空着的 InvocationId 可以补上，并且只能补一次。 */
    @Test
    void aConclusionIsFinal() {
        setPhase(DeployPhase.DISPATCHING);
        assertTrue(
            recordService.finish(
                id,
                DeployPhase.DISPATCHING,
                DeployOutcome.failure("VOLCANO_DISPATCH_UNKNOWN", "unknown")));

        for (DeployPhase expected :
            List.of(DeployPhase.PENDING, DeployPhase.DISPATCHING, DeployPhase.INVOKED)) {
            assertFalse(recordService.finish(id, expected, SUCCESS));
        }
        assertTrue(recordService.fillInvocationId(id, "ivk-late"));
        assertFalse(recordService.fillInvocationId(id, "ivk-later"));

        VolcanoDeployBuildEntity build = build();
        assertEquals("FAILURE", build.getResult());
        assertEquals("VOLCANO_DISPATCH_UNKNOWN", build.getErrorCode());
        assertEquals("ivk-late", build.getInvocationId());
    }

    /** 框架一侧只写 volcano_deploy_status，不动 Runner 写的列；反过来也一样。 */
    @Test
    void theFrameworkStatusAndTheProgressAreWrittenSeparately() {
        start(0);
        assertEquals(BuildStatus.RUNNING, build().getStatus());
        assertEquals(DeployPhase.PENDING, build().getPhase());

        assertTrue(recordService.claim(id, "firefly-" + id, "release-1"));
        assertTrue(recordService.markInvoked(id, "ivk-1", "req-1"));
        VolcanoDeployBuildEntity invoked = build();
        assertEquals(BuildStatus.RUNNING, invoked.getStatus());

        // 消息重试时会再启动一次：成功，进度不变。
        start(0);
        assertEquals(invoked, build());
        assertThrows(IllegalStateException.class, () -> start(1));
        assertEquals(invoked, build());
    }

    @Test
    void theTerminalStatusMustMatchTheRecordedResult() {
        for (DeployPhase phase :
            List.of(DeployPhase.PENDING, DeployPhase.DISPATCHING, DeployPhase.INVOKED)) {
            setPhase(phase);
            assertFalse(pluginBuild.updatePluginBuild(id, BuildStatus.FAILURE, 0));
        }
        setPhase(DeployPhase.INVOKED);
        assertTrue(recordService.finish(id, DeployPhase.INVOKED, SUCCESS));
        VolcanoDeployBuildEntity finished = build();

        assertFalse(pluginBuild.updatePluginBuild(id, BuildStatus.FAILURE, 0));
        assertFalse(pluginBuild.updatePluginBuild(id, BuildStatus.SUCCESS, 1));
        assertEquals(finished, build());
        assertTrue(pluginBuild.updatePluginBuild(id, BuildStatus.SUCCESS, 0));
        assertTrue(pluginBuild.updatePluginBuild(id, BuildStatus.SUCCESS, 0), "idempotent");
        assertEquals(finished.setStatus(BuildStatus.SUCCESS), build());
    }

    /** 启动和准备重试都属于消息事务或重试事务，不能自己开一个。 */
    @Test
    void startAndRetryRequireATransaction() {
        assertThrows(
            IllegalTransactionStateException.class, () -> pluginBuild.startPluginBuild(id, 0));
        assertThrows(
            IllegalTransactionStateException.class,
            () -> pluginBuild.prepareRetry(jobBuildId, 1));
    }

    @Test
    void everyAttemptHasItsOwnRecord() {
        setPhase(DeployPhase.FINISHED);
        transactionTemplate.executeWithoutResult(
            status -> pluginBuild.prepareRetry(jobBuildId, 1));

        Long newId = pluginBuild.getPluginBuildIDByJobBuildID(jobBuildId);
        assertTrue(newId > id);
        assertEquals(jobBuildId, pluginBuild.getJobBuildID(newId));
        // 同一次尝试不能有两条。
        assertThrows(
            DataIntegrityViolationException.class,
            () ->
                transactionTemplate.executeWithoutResult(
                    status -> pluginBuild.prepareRetry(jobBuildId, 1)));
        assertEquals(newId, pluginBuild.getPluginBuildIDByJobBuildID(jobBuildId));
    }

    /** 别的服务给出的内容可能很长，也可能是多字节字符：截断到列宽，写得进去。 */
    @Test
    void longValuesFitIntoTheColumns() {
        setPhase(DeployPhase.INVOKED);
        String output =
            OutputSanitizer.sanitizeOutput(
                Base64.getEncoder()
                    .encodeToString("输出😀".repeat(10_000).getBytes(StandardCharsets.UTF_8)));

        assertTrue(
            recordService.finish(
                id,
                DeployPhase.INVOKED,
                DeployOutcome.builder()
                    .result(BuildStatus.FAILURE)
                    .errorCode("E".repeat(500))
                    .errorMessage("错误😀".repeat(1000))
                    .providerErrorCode("P".repeat(500))
                    .providerErrorMessage("消息".repeat(1000))
                    .providerRequestId("R".repeat(500))
                    .commandOutput(output)
                    .build()));

        VolcanoDeployBuildEntity build = build();
        assertEquals("E".repeat(64), build.getErrorCode());
        assertEquals("P".repeat(128), build.getProviderErrorCode());
        assertEquals("R".repeat(128), build.getProviderRequestId());
        assertTrue(build.getErrorMessage().startsWith("错误😀错误😀"));
        assertEquals("消息".repeat(512), build.getProviderErrorMessage());
        assertEquals(output, build.getCommandOutput());
    }

    /** 已有环境执行的迁移脚本，与新环境的 v1.sql 建出同样的表。 */
    @Test
    void theMigrationCreatesTheSameTablesAsV1() throws IOException {
        String v1 = resource("v1.sql");
        String migration = resource("v5_volcano_deploy.sql");
        for (String table : List.of("volcano_deploy_config", "volcano_deploy_build")) {
            assertEquals(createTable(v1, table), createTable(migration, table));
        }
        assertNull(build().getFinishedAt());
    }

    private static String createTable(String script, String table) {
        Matcher matcher =
            Pattern.compile("(?s)CREATE TABLE `firefly`\\.`" + table + "`.*?\n\\);")
                .matcher(script);
        assertTrue(matcher.find(), table);
        return matcher.group();
    }

    private static String resource(String path) throws IOException {
        return new ClassPathResource(path).getContentAsString(StandardCharsets.UTF_8);
    }

    private void start(int executionAttempt) {
        transactionTemplate.executeWithoutResult(
            status -> pluginBuild.startPluginBuild(id, executionAttempt));
    }

    /** 直接改成某个 phase，其他列填上到了那一步会有的值。 */
    private void setPhase(DeployPhase phase) {
        boolean claimed = phase != DeployPhase.PENDING;
        jdbcTemplate.update(
            "UPDATE volcano_deploy_build SET phase = ?, result = ?, invocation_name = ?"
                + " WHERE id = ?",
            phase.name(),
            phase == DeployPhase.FINISHED ? "FAILURE" : "",
            claimed ? "firefly-" + id : null,
            id);
    }

    private VolcanoDeployBuildEntity build() {
        return recordService.load(id).build();
    }
}
