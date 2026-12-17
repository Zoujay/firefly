package firefly.artifact.support;

import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;

import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.client.ExpectedCount;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.RequestMatcher;
import org.springframework.test.web.client.ResponseActions;
import org.springframework.test.web.client.ResponseCreator;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 集成测试里模拟的制品库服务：一个绑在 ArtifactServiceClient 上的 MockRestServiceServer。
 *
 * <p>每收到一次请求，它都记下那一刻调用线程上有没有数据库事务，以及流水线服务各张表里已经提交的
 * 行数。测试据此说明：调用制品库服务时没有事务，并且那时还什么都没有写。
 */
public class MockArtifactService {

    public static final String BASE_URL = "http://artifact-service.test";

    /** 创建流水线和建单会写到的表。 */
    private static final List<String> TABLES =
        List.of(
            "pipeline_config",
            "stage_config",
            "job_config",
            "job_relation",
            "text_plugin_config",
            "volcano_deploy_config",
            "artifact_trigger_config",
            "volcano_engine",
            "pipeline_build",
            "stage_build",
            "job_build",
            "text_plugin_build",
            "volcano_deploy_build",
            "artifact_trigger",
            "volcano_trigger",
            "outbox_event");

    private final MockRestServiceServer server;
    private final JdbcTemplate jdbcTemplate;
    private final List<Call> calls = new CopyOnWriteArrayList<>();

    public MockArtifactService(MockRestServiceServer server, JdbcTemplate jdbcTemplate) {
        this.server = server;
        this.jdbcTemplate = jdbcTemplate;
    }

    /** 清掉上一个测试留下的期望和记录。 */
    public void reset() {
        server.reset();
        calls.clear();
    }

    /**
     * 期望恰好收到一次这样的请求。没有声明过的请求、多出来的请求都会让发起请求的那一方立即失败。
     *
     * @param pathAndQuery 路径和查询串，例如 /api/artifacts/repositories/repo-1
     */
    public void expect(
        HttpMethod httpMethod,
        String pathAndQuery,
        ResponseCreator response,
        RequestMatcher... more) {
        ResponseActions actions =
            server
                .expect(ExpectedCount.once(), requestTo(BASE_URL + pathAndQuery))
                .andExpect(method(httpMethod));
        for (RequestMatcher matcher : more) {
            actions = actions.andExpect(matcher);
        }
        actions.andRespond(
            request -> {
                calls.add(new Call(pathAndQuery, isTransactionBound(), rowCounts()));
                return response.createResponse(request);
            });
    }

    /** 声明过的请求都收到了。 */
    public void verify() {
        server.verify();
    }

    public List<Call> calls() {
        return List.copyOf(calls);
    }

    /** 各张表里已经提交的行数。 */
    public Map<String, Long> rowCounts() {
        Map<String, Long> counts = new LinkedHashMap<>();
        for (String table : TABLES) {
            counts.put(
                table, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Long.class));
        }
        return counts;
    }

    private static boolean isTransactionBound() {
        return TransactionSynchronizationManager.isActualTransactionActive()
            || TransactionSynchronizationManager.isSynchronizationActive()
            || !TransactionSynchronizationManager.getResourceMap().isEmpty();
    }

    /**
     * 模拟的制品库服务收到的一次请求。
     *
     * @param transactionBound 那一刻调用线程上有没有事务或绑定的连接
     * @param rowCounts 那一刻各张表里已经提交的行数
     */
    public record Call(String pathAndQuery, boolean transactionBound, Map<String, Long> rowCounts) {

    }
}
