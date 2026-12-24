package firefly.query;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import firefly.support.FireflyIntegrationTest;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.EncodedResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 在一个已有的安装上真正执行 v6_build_times.sql：它里面有带子查询的 UPDATE，只比较文本发现不了语法错误。
 *
 * <p>测试上下文的数据库由 v1.sql 建成，代表新环境。这里另外启动一个 MySQL 容器代表已有环境：先执行去掉
 * v6 新增内容的 v1.sql，写入几次旧的执行，再执行 v6。之后旧的执行要补上触发时间，v6 改过的每张表要和
 * 新环境里的完全一样：比较两边的 SHOW CREATE TABLE，列和索引的定义、顺序都算在内。
 *
 * <p>这是 {@code VolcanoDeployRecordIntegrationTests#theMigrationCreatesTheSameTablesAsV1} 里文本比较的加强版。
 */
@FireflyIntegrationTest
class BuildTimeMigrationIntegrationTests {

    /**
     * v6 改的五张表，以及它给每张表加的列和索引，也就是 v1.sql 在这几张表里多出来的那几行。
     *
     * <p>有意写在这里，而不是从 v6 里解析出来：v6 漏了 v1 里有的某一项时，旧库就缺这一项，执行 v6 之后
     * 仍然缺，比较才能发现。
     */
    private static final List<TableAdditions> V6_ADDITIONS =
        List.of(
            new TableAdditions(
                "pipeline_build",
                List.of(
                    "created_at",
                    "started_at",
                    "finished_at",
                    "idx_pipeline_build_status",
                    "idx_pipeline_build_pipeline_status",
                    "idx_pipeline_build_created")),
            new TableAdditions("stage_build", List.of("started_at", "finished_at")),
            new TableAdditions("job_build", List.of("started_at", "finished_at")),
            new TableAdditions("job_config", List.of("idx_job_config_stage")),
            new TableAdditions("artifact_trigger", List.of("idx_artifact_trigger_artifact")));

    private static final long ARTIFACT_BUILD_ID = 1L;
    private static final long GITHUB_BUILD_ID = 2L;
    private static final long UNTRIGGERED_BUILD_ID = 3L;

    private static final LocalDateTime ARTIFACT_TRIGGERED_AT =
        LocalDateTime.parse("2026-12-20T08:15:30.123456");
    private static final LocalDateTime GITHUB_TRIGGERED_AT =
        LocalDateTime.parse("2026-12-21T09:16:31.654321");

    /** 已有环境：v6 之前的表结构，在 {@link #upgradeAnExistingInstall()} 里执行过 v6。 */
    private static MySQLContainer<?> existingInstall;

    private static JdbcTemplate existingDatabase;

    /** 测试上下文的数据库，也就是新环境。 */
    @Autowired
    private JdbcTemplate jdbcTemplate;

    /** 一张表的名字，和 v6 给它加的列、索引的名字。 */
    private record TableAdditions(String table, List<String> names) {

    }

    /** 一次执行的三个时间列。 */
    private record BuildTimes(
        LocalDateTime createdAt, LocalDateTime startedAt, LocalDateTime finishedAt) {

    }

    @BeforeAll
    static void upgradeAnExistingInstall() throws IOException, SQLException {
        existingInstall =
            new MySQLContainer<>(DockerImageName.parse("mysql:8.4")).withDatabaseName("firefly");
        existingInstall.start();
        DriverManagerDataSource dataSource =
            new DriverManagerDataSource(
                existingInstall.getJdbcUrl(),
                existingInstall.getUsername(),
                existingInstall.getPassword());
        existingDatabase = new JdbcTemplate(dataSource);

        execute(
            dataSource,
            new ByteArrayResource(
                schemaBeforeV6().getBytes(StandardCharsets.UTF_8),
                "v1.sql without the v6 additions"));
        insertBuildsOfAnExistingInstall();
        execute(dataSource, new ClassPathResource("v6_build_times.sql"));
    }

    @AfterAll
    static void stopTheExistingInstall() {
        if (existingInstall != null) {
            existingInstall.stop();
        }
    }

    /** 制品库和 GitHub 来源的执行补上触发记录的时间，没有触发记录的保持 NULL；开始、结束时间都不补。 */
    @Test
    void backfillsTheTriggerTimeOfExistingBuilds() {
        assertEquals(
            new BuildTimes(ARTIFACT_TRIGGERED_AT, null, null), buildTimes(ARTIFACT_BUILD_ID));
        assertEquals(new BuildTimes(GITHUB_TRIGGERED_AT, null, null), buildTimes(GITHUB_BUILD_ID));
        assertEquals(new BuildTimes(null, null, null), buildTimes(UNTRIGGERED_BUILD_ID));
    }

    /** 执行过 v6 的已有环境和用 v1.sql 建的新环境，v6 改过的表完全一样。 */
    @Test
    void upgradesTheTablesToTheDefinitionsOfV1() {
        for (TableAdditions additions : V6_ADDITIONS) {
            assertEquals(
                showCreateTable(jdbcTemplate, additions.table()),
                showCreateTable(existingDatabase, additions.table()),
                additions.table());
        }
    }

    /**
     * v6 之前的表结构：在 v1.sql 里这五张表的 CREATE TABLE 中，去掉声明 v6 新增的列和索引的那几行。只在这几张
     * 表里找，因为别的表也有 created_at 这样的列。
     */
    private static String schemaBeforeV6() throws IOException {
        String schema = new ClassPathResource("v1.sql").getContentAsString(StandardCharsets.UTF_8);
        for (TableAdditions additions : V6_ADDITIONS) {
            String createTable = createTable(schema, additions.table());
            String beforeV6 = createTable;
            for (String name : additions.names()) {
                beforeV6 = removeDeclaration(beforeV6, additions.table(), name);
            }
            // 去掉的是最后几行时，剩下的最后一行后面还留着逗号。
            beforeV6 = beforeV6.replaceFirst(",\n\\);$", "\n);");
            schema = schema.replace(createTable, beforeV6);
        }
        return schema;
    }

    /** v1.sql 里这张表的 CREATE TABLE 语句，必须正好有一条。 */
    private static String createTable(String script, String table) {
        Matcher matcher =
            Pattern.compile("(?s)CREATE TABLE `firefly`\\.`" + table + "`.*?\n\\);")
                .matcher(script);
        assertTrue(matcher.find(), table);
        String createTable = matcher.group();
        assertFalse(matcher.find(), table);
        return createTable;
    }

    /** 去掉声明这一列或这个索引的那一行，必须正好有一行。 */
    private static String removeDeclaration(String createTable, String table, String name) {
        Matcher matcher =
            Pattern.compile("(?m)^[ \\t]*(?:INDEX[ \\t]+)?`" + name + "`[ \\t].*\n")
                .matcher(createTable);
        assertTrue(matcher.find(), table + "." + name + " is not declared in v1.sql");
        int start = matcher.start();
        int end = matcher.end();
        assertFalse(matcher.find(), table + "." + name + " is declared twice in v1.sql");
        return createTable.substring(0, start) + createTable.substring(end);
    }

    /** 已有环境里的三次执行：制品库来源的，GitHub Webhook 触发的，和没有触发记录的（比如旧版 VOLCANO 来源）。 */
    private static void insertBuildsOfAnExistingInstall() {
        for (long id : List.of(ARTIFACT_BUILD_ID, GITHUB_BUILD_ID, UNTRIGGERED_BUILD_ID)) {
            existingDatabase.update(
                "INSERT INTO pipeline_build (id, pipeline_id, pipeline_status, execution_attempt)"
                    + " VALUES (?, ?, 'SUCCESS', 0)",
                id,
                100 + id);
        }
        existingDatabase.update(
            """
                INSERT INTO artifact_trigger
                    (pipeline_id, pipeline_build_id, repository_id, repository_name, artifact_name,
                     upload_name, version, is_snapshot, size_bytes, sha256, uploaded_at, created_at)
                VALUES (?, ?, '2bde527f-263d-45a0-ba1e-d24539d1d31f', 'demo',
                        'order-service-1.8.2.jar', 'order-service', '1.8.2', 0, 1024, ?, ?, ?)
                """,
            100 + ARTIFACT_BUILD_ID,
            ARTIFACT_BUILD_ID,
            "a".repeat(64),
            ARTIFACT_TRIGGERED_AT.minusHours(1),
            ARTIFACT_TRIGGERED_AT);
        existingDatabase.update(
            """
                INSERT INTO github_trigger
                    (delivery_id, pipeline_id, pipeline_build_id, github_repository_id,
                     github_repo_url, event_type, source_branch, head_sha, created_at)
                VALUES ('8f2d5e60-0b8a-11f0-9a1c-6a0d4f1c2b3e', ?, ?, 4242,
                        'https://github.com/example/order-service', 'push', 'main', ?, ?)
                """,
            100 + GITHUB_BUILD_ID,
            GITHUB_BUILD_ID,
            "b".repeat(40),
            GITHUB_TRIGGERED_AT);
    }

    private static BuildTimes buildTimes(long id) {
        return existingDatabase.queryForObject(
            "SELECT created_at, started_at, finished_at FROM pipeline_build WHERE id = ?",
            (resultSet, row) ->
                new BuildTimes(
                    resultSet.getObject("created_at", LocalDateTime.class),
                    resultSet.getObject("started_at", LocalDateTime.class),
                    resultSet.getObject("finished_at", LocalDateTime.class)),
            id);
    }

    /** SHOW CREATE TABLE 的结果，去掉 AUTO_INCREMENT=n：它只说明写过多少行，不属于表结构。 */
    private static String showCreateTable(JdbcTemplate jdbc, String table) {
        String createTable =
            jdbc.queryForObject(
                "SHOW CREATE TABLE `firefly`.`" + table + "`",
                (resultSet, row) -> resultSet.getString(2));
        assertNotNull(createTable, table);
        return createTable.replaceFirst(" AUTO_INCREMENT=\\d+", "");
    }

    private static void execute(DriverManagerDataSource dataSource, Resource script)
        throws SQLException {
        try (Connection connection = dataSource.getConnection()) {
            ScriptUtils.executeSqlScript(
                connection, new EncodedResource(script, StandardCharsets.UTF_8));
        }
    }
}
