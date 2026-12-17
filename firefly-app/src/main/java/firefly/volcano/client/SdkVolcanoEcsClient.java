package firefly.volcano.client;

import com.volcengine.ApiClient;
import com.volcengine.ApiException;
import com.volcengine.ErrorUtils;
import com.volcengine.ecs.EcsApi;
import com.volcengine.ecs.model.DescribeCloudAssistantStatusRequest;
import com.volcengine.ecs.model.DescribeCloudAssistantStatusResponse;
import com.volcengine.ecs.model.DescribeInvocationResultsRequest;
import com.volcengine.ecs.model.DescribeInvocationResultsResponse;
import com.volcengine.ecs.model.DescribeInvocationsRequest;
import com.volcengine.ecs.model.DescribeInvocationsResponse;
import com.volcengine.ecs.model.InstanceForDescribeCloudAssistantStatusOutput;
import com.volcengine.ecs.model.InvocationForDescribeInvocationsOutput;
import com.volcengine.ecs.model.InvocationResultForDescribeInvocationResultsOutput;
import com.volcengine.ecs.model.RunCommandRequest;
import com.volcengine.ecs.model.RunCommandResponse;
import com.volcengine.model.ResponseMetadata;
import com.volcengine.sign.Credentials;

import firefly.artifact.support.NoTransaction;
import firefly.volcano.bootstrap.OutputSanitizer;
import firefly.volcano.client.VolcanoApiException.Kind;
import firefly.volcano.config.VolcanoProperties;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.SocketTimeoutException;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * 用火山官方 SDK 实现 {@link VolcanoEcsClient}。SDK 的类型只出现在这个类里。
 *
 * <p>两件事由这个类保证：
 *
 * <ul>
 *   <li>一次方法调用最多发出一个请求。SDK 和它用的 OkHttp 2.x 默认都会重试，这里全部关掉。
 *   <li>SDK 的异常不出这个类。它们的内容里可能有整个响应体，甚至带着命令正文的请求地址（SDK 用
 *       GET 调用 RunCommand，参数都在地址里），所以只取出错误码、消息和 RequestId，脱敏之后放进
 *       {@link VolcanoApiException}，原始异常不作为 cause 带上。
 * </ul>
 */
public class SdkVolcanoEcsClient implements VolcanoEcsClient {

    private static final int PAGE_SIZE = 100;

    /** 作业名称是随机生成的，正常情况下第一页就能分出有没有；这个上限只是不让翻页停不下来。 */
    private static final int MAX_PAGES = 20;

    /** 含义是"被限流，没有执行"的错误码，取自 SDK 内置的重试错误码。HTTP 429 不看错误码。 */
    private static final Set<String> THROTTLING_CODES =
        Set.of(
            "ProvisionedThroughputExceededException",
            "RequestLimitExceeded",
            "RequestThrottled",
            "RequestThrottledException",
            "Throttling",
            "ThrottlingException",
            "TooManyRequestsException");

    /** 含义是"超时或者出错"的错误码，同样取自那里。不管 HTTP 状态码是多少，都不说明没有执行。 */
    private static final Set<String> UNCERTAIN_CODES =
        Set.of("RequestError", "RequestTimeout", "RequestTimeoutException", "ResponseTimeout");

    private static final int HTTP_REQUEST_TIMEOUT = 408;
    private static final int HTTP_TOO_MANY_REQUESTS = 429;

    private final EcsApi api;

    /** 不能出现在异常消息里的值。火山的错误消息会带上 AccessKey ID，例如 AK 无效的时候。 */
    private final List<String> secrets;

    SdkVolcanoEcsClient(EcsApi api, VolcanoProperties properties) {
        this.api = api;
        this.secrets = List.of(properties.getAccessKeyId(), properties.getSecretAccessKey());
    }

    public static SdkVolcanoEcsClient create(VolcanoProperties properties) {
        return new SdkVolcanoEcsClient(new EcsApi(apiClient(properties)), properties);
    }

    static ApiClient apiClient(VolcanoProperties properties) {
        ApiClient client = new ApiClient();
        client.setCredentials(
            Credentials.getCredentials(
                properties.getAccessKeyId(), properties.getSecretAccessKey()));
        client.setRegion(properties.getRegion());
        client.setEndpoint(properties.getEcsEndpoint());
        client.setConnectTimeout((int) properties.getEcs().getConnectTimeout().toMillis());
        client.setReadTimeout((int) properties.getEcs().getReadTimeout().toMillis());

        // RunCommand 重复调用就是重复执行：SDK 的自动重试、连接层的重试和重定向都关掉。
        client.setAutoRetry(false);
        client.getHttpClient().setRetryOnConnectionFailure(false);
        client.getHttpClient().setFollowRedirects(false);
        client.getHttpClient().setFollowSslRedirects(false);
        // 不复用连接。连接层的重试关掉之后，用到一条已经被对方关闭的旧连接时，请求根本没有发出，
        // 看起来却和"发出之后断线"一样，一次本来没有问题的部署会因此失败。
        client.setMaxIdleConns(0);
        // SDK 的调试日志会输出请求地址和响应体，里面有命令正文。即使有人把日志级别调成 DEBUG，
        // 也不输出。
        client.setLogLevel(0L);
        return client;
    }

    @Override
    public Optional<CloudAssistantStatus> describeCloudAssistantStatus(String instanceId) {
        DescribeCloudAssistantStatusResponse response =
            call(
                "DescribeCloudAssistantStatus",
                () ->
                    api.describeCloudAssistantStatus(
                        new DescribeCloudAssistantStatusRequest()
                            .instanceIds(List.of(instanceId))));
        for (InstanceForDescribeCloudAssistantStatusOutput instance :
            orEmpty(response.getInstances())) {
            if (instanceId.equals(instance.getInstanceId())) {
                return Optional.of(
                    new CloudAssistantStatus(
                        instanceId,
                        orEmpty(instance.getOsType()),
                        orEmpty(instance.getStatus()),
                        orEmpty(instance.getClientVersion()),
                        orEmpty(instance.getLastHeartbeatTime())));
            }
        }
        return Optional.empty();
    }

    @Override
    public DispatchedCommand runCommand(RunCommandSpec spec) {
        String operation = "RunCommand";
        RunCommandResponse response =
            call(
                operation,
                () ->
                    api.runCommand(
                        new RunCommandRequest()
                            .type("Shell")
                            .contentEncoding("Base64")
                            .commandContent(spec.commandContent())
                            .instanceIds(List.of(spec.instanceId()))
                            .invocationName(spec.invocationName())
                            .invocationDescription(spec.invocationDescription())
                            .username(spec.username())
                            .timeout(spec.timeoutSeconds())));
        ResponseMetadata metadata = response.getResponseMetadata();
        String requestId = metadata == null ? "" : orEmpty(metadata.getRequestId());
        String invocationId = orEmpty(response.getInvocationId());
        if (invocationId.isBlank()) {
            // 没有 InvocationId 就不知道命令有没有创建，要按名称去查。
            throw new VolcanoApiException(
                operation, Kind.UNKNOWN, 0, "", "", requestId, "response has no InvocationId");
        }
        return new DispatchedCommand(invocationId, requestId);
    }

    /** DescribeInvocations 的 InvocationName 是模糊匹配，所以还要在这里按完全相同过滤。 */
    @Override
    public Optional<String> findInvocationIdByName(String invocationName) {
        for (int pageNumber = 1; pageNumber <= MAX_PAGES; pageNumber++) {
            int page = pageNumber;
            DescribeInvocationsResponse response =
                call(
                    "DescribeInvocations",
                    () ->
                        api.describeInvocations(
                            new DescribeInvocationsRequest()
                                .invocationName(invocationName)
                                .pageNumber(page)
                                .pageSize(PAGE_SIZE)));
            List<InvocationForDescribeInvocationsOutput> invocations =
                orEmpty(response.getInvocations());
            for (InvocationForDescribeInvocationsOutput invocation : invocations) {
                String invocationId = orEmpty(invocation.getInvocationId());
                if (invocationName.equals(invocation.getInvocationName())
                    && !invocationId.isBlank()) {
                    return Optional.of(invocationId);
                }
            }
            if (invocations.size() < PAGE_SIZE) {
                return Optional.empty();
            }
        }
        return Optional.empty();
    }

    @Override
    public Optional<InvocationResult> describeInvocationResult(
        String invocationId, String instanceId) {
        DescribeInvocationResultsResponse response =
            call(
                "DescribeInvocationResults",
                () ->
                    api.describeInvocationResults(
                        new DescribeInvocationResultsRequest()
                            .invocationId(invocationId)
                            .instanceId(instanceId)));
        for (InvocationResultForDescribeInvocationResultsOutput result :
            orEmpty(response.getInvocationResults())) {
            if (instanceId.equals(result.getInstanceId())) {
                return Optional.of(
                    new InvocationResult(
                        orEmpty(result.getInvocationResultStatus()),
                        result.getExitCode(),
                        orEmpty(result.getErrorCode()),
                        redact(orEmpty(result.getErrorMessage())),
                        orEmpty(result.getOutput()),
                        orEmpty(result.getStartTime()),
                        orEmpty(result.getEndTime())));
            }
        }
        return Optional.empty();
    }

    private <T> T call(String operation, SdkCall<T> sdkCall) {
        NoTransaction.require("Calling Volcano ECS " + operation);
        T response;
        try {
            response = sdkCall.execute();
        } catch (ApiException exception) {
            throw translate(operation, exception);
        } catch (RuntimeException | LinkageError | AssertionError failure) {
            // SDK 没有包装的失败，例如响应体是空的时候它会抛出 NullPointerException。消息里可能有
            // 请求地址，所以只留下类名。
            throw unknown(operation, failure.getClass().getName());
        }
        if (response == null) {
            throw unknown(operation, "response has no Result");
        }
        return response;
    }

    private VolcanoApiException translate(String operation, ApiException exception) {
        restoreInterruptFlag(exception);
        // 响应里没有错误码时，SDK 会自己填上 UnknownError、SerializationError 之类的值。这里直接
        // 从响应体里取，这样"有没有火山的错误码"才可靠：代理返回的 4xx 不能当成火山拒绝了请求。
        ResponseMetadata metadata =
            ErrorUtils.metadata(
                exception.getResponseBody(), null, exception.getResponseHeaders());
        com.volcengine.model.Error error = metadata.getError();
        String code = error == null ? "" : orEmpty(error.getCode());
        String message = error == null ? "" : redact(orEmpty(error.getMessage()));
        int httpStatus = exception.getCode();
        return new VolcanoApiException(
            operation,
            classify(httpStatus, code),
            httpStatus,
            code,
            message,
            orEmpty(metadata.getRequestId()),
            code.isEmpty() ? redact(reason(exception)) : "");
    }

    /**
     * 请求有没有被执行。只有火山明确拒绝（4xx，并且带着它的错误码）才算没有执行；拿不准的一律是
     * UNKNOWN。408 和超时类的错误码说的是超时，不说明请求没有被执行。
     */
    static Kind classify(int httpStatus, String providerCode) {
        if (httpStatus == HTTP_TOO_MANY_REQUESTS || THROTTLING_CODES.contains(providerCode)) {
            return Kind.THROTTLED;
        }
        boolean uncertain =
            httpStatus == HTTP_REQUEST_TIMEOUT
                || providerCode.isEmpty()
                || UNCERTAIN_CODES.contains(providerCode);
        boolean clientError = httpStatus >= 400 && httpStatus < 500;
        return clientError && !uncertain ? Kind.REJECTED : Kind.UNKNOWN;
    }

    private static VolcanoApiException unknown(String operation, String reason) {
        return new VolcanoApiException(operation, Kind.UNKNOWN, 0, "", "", "", reason);
    }

    /** 没有火山的错误码时，说明发生了什么。网络错误带上消息，其他异常的消息里可能有响应内容。 */
    private static String reason(ApiException exception) {
        Throwable cause = exception.getCause();
        if (cause instanceof IOException) {
            return cause.getClass().getName() + ": " + cause.getMessage();
        }
        return cause == null ? "response has no error code" : cause.getClass().getName();
    }

    /**
     * 线程被中断时，OkHttp 用 Thread.interrupted() 发现它，中断标志随之被清掉。这里补回去，调用方
     * 才知道失败的原因是中断。读取超时也是 InterruptedIOException 的子类，要排除。
     */
    private static void restoreInterruptFlag(ApiException exception) {
        Throwable cause = exception.getCause();
        if (cause instanceof InterruptedIOException
            && !(cause instanceof SocketTimeoutException)) {
            Thread.currentThread().interrupt();
        }
    }

    private String redact(String text) {
        String redacted = OutputSanitizer.redactUrls(text);
        for (String secret : secrets) {
            redacted = redacted.replace(secret, OutputSanitizer.REDACTED);
        }
        return redacted;
    }

    private static String orEmpty(String value) {
        return value == null ? "" : value;
    }

    private static <T> List<T> orEmpty(List<T> values) {
        return values == null ? List.of() : values;
    }

    @FunctionalInterface
    private interface SdkCall<T> {

        T execute() throws ApiException;
    }
}
