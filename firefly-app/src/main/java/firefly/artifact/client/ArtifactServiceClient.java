package firefly.artifact.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import firefly.artifact.config.ArtifactClientProperties;
import firefly.artifact.dto.ArtifactRepositoryInfo;
import firefly.artifact.dto.ArtifactRepositoryRef;
import firefly.artifact.dto.DownloadUrlRequest;
import firefly.artifact.dto.DownloadUrlResult;
import firefly.artifact.dto.SelectableArtifactsPage;
import firefly.artifact.dto.SelectedArtifactInfo;
import firefly.artifact.exception.ArtifactErrorCodes;
import firefly.artifact.exception.ArtifactException;
import firefly.artifact.support.NoTransaction;

import lombok.extern.slf4j.Slf4j;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.util.StringUtils;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;

/**
 * 流水线服务访问制品库服务的唯一入口，一共四个调用：查询单个制品库、可选制品、所选制品、下载地址。
 *
 * <ul>
 *   <li>四个调用都必须在数据库事务之外，每个调用的入口先断言线程上没有事务和池化连接。
 *   <li>制品库服务的响应带有错误码时，原样使用它的状态码、错误码和消息。
 *   <li>连接失败、超时，或者响应里没有错误码（例如网关返回的 502）时，结果是
 *       503 ARTIFACT_SERVICE_UNAVAILABLE。
 *   <li>不自动重试：创建和执行由使用者重新提交，部署 Job 以失败结束。
 *   <li>下载地址接口的响应带有预签名地址，所以这里从不把响应体写进日志，也不把它放进异常。
 * </ul>
 */
@Slf4j
public class ArtifactServiceClient {

    private static final String REPOSITORY = "/api/artifacts/repositories/{repositoryId}";
    private static final String INTERNAL = "/internal/artifacts/repositories/{repositoryId}";
    private static final String SELECTABLE = INTERNAL + "/selectable-artifacts";
    private static final String SELECTED = SELECTABLE + "/{artifactName}";
    private static final String DOWNLOAD_URL =
        INTERNAL + "/artifacts/{artifactName}/download-url";

    private final RestClient restClient;
    private final ObjectMapper objectMapper;

    public ArtifactServiceClient(
        ArtifactClientProperties properties,
        RestClient.Builder restClientBuilder,
        ObjectMapper objectMapper) {
        String baseUrl =
            StringUtils.trimTrailingCharacter(properties.getService().getBaseUrl().trim(), '/');
        this.restClient = restClientBuilder.clone().baseUrl(baseUrl).build();
        this.objectMapper = objectMapper;
    }

    /** 查询单个制品库。返回的制品库不一定是 ACTIVE，由调用方判断。 */
    public ArtifactRepositoryInfo getRepository(String repositoryId) {
        String operation = "read the artifact repository";
        ArtifactRepositoryInfo repository =
            execute(
                operation,
                () ->
                    restClient
                        .get()
                        .uri(REPOSITORY, repositoryId)
                        .retrieve()
                        .body(ArtifactRepositoryInfo.class));
        if (!repositoryId.equals(repository.id())
            || anyBlank(repository.name(), repository.type(), repository.status())) {
            throw invalidResponse(operation);
        }
        return repository;
    }

    /**
     * 可选制品：最近 limit 个制品里的一页。
     *
     * @param uploadName 流水线触发源限定的上传名；没有限定时传 null 或空字符串
     * @param limit 可选范围的大小，来自流水线服务自己的配置
     */
    public SelectableArtifactsPage listSelectableArtifacts(
        String repositoryId, String uploadName, int limit, int page, int size) {
        String operation = "list the selectable artifacts";
        Map<String, Object> variables = new HashMap<>();
        variables.put("repositoryId", repositoryId);
        variables.put("limit", limit);
        variables.put("page", page);
        variables.put("size", size);
        String template =
            withUploadName(SELECTABLE + "?limit={limit}&page={page}&size={size}", uploadName);
        if (StringUtils.hasText(uploadName)) {
            variables.put("uploadName", uploadName);
        }
        SelectableArtifactsPage result =
            execute(
                operation,
                () ->
                    restClient
                        .get()
                        .uri(template, variables)
                        .retrieve()
                        .body(SelectableArtifactsPage.class));
        if (!isRepository(result.repository(), repositoryId) || result.items() == null) {
            throw invalidResponse(operation);
        }
        return result;
    }

    /**
     * 所选制品：制品库服务核对这个制品存在、符合上传名限定、在可选范围内，并返回它此刻的信息。
     *
     * @param uploadName 流水线触发源限定的上传名；没有限定时传 null 或空字符串
     * @param limit 可选范围的大小，来自流水线服务自己的配置
     */
    public SelectedArtifactInfo getSelectableArtifact(
        String repositoryId, String artifactName, String uploadName, int limit) {
        String operation = "check the selected artifact";
        Map<String, Object> variables = new HashMap<>();
        variables.put("repositoryId", repositoryId);
        variables.put("artifactName", artifactName);
        variables.put("limit", limit);
        String template = withUploadName(SELECTED + "?limit={limit}", uploadName);
        if (StringUtils.hasText(uploadName)) {
            variables.put("uploadName", uploadName);
        }
        SelectedArtifactInfo selected =
            execute(
                operation,
                () ->
                    restClient
                        .get()
                        .uri(template, variables)
                        .retrieve()
                        .body(SelectedArtifactInfo.class));
        // 这份结果会被存成构建的制品快照，部署时按它核对内容，所以字段不全时宁可失败。
        boolean complete =
            isRepository(selected.repository(), repositoryId)
                && artifactName.equals(selected.artifactName())
                && !anyBlank(selected.uploadName(), selected.version(), selected.sha256())
                && selected.extension() != null
                && selected.snapshot() != null
                && selected.sizeBytes() != null
                && selected.sizeBytes() >= 0
                && selected.uploadedAt() != null;
        if (!complete) {
            throw invalidResponse(operation);
        }
        return selected;
    }

    /**
     * 下载地址：只允许 GET 这一个对象的预签名地址，短期有效。
     *
     * @param sha256 构建的制品快照里的 SHA-256
     * @param sizeBytes 构建的制品快照里的大小
     */
    public DownloadUrlResult createDownloadUrl(
        String repositoryId, String artifactName, String sha256, long sizeBytes) {
        String operation = "create the artifact download URL";
        DownloadUrlResult result =
            execute(
                operation,
                () ->
                    restClient
                        .post()
                        .uri(DOWNLOAD_URL, repositoryId, artifactName)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(new DownloadUrlRequest(sha256, sizeBytes))
                        .retrieve()
                        .body(DownloadUrlResult.class));
        // 地址里绑定了 VersionId 时没有需要带上的请求头，这时 headers 可以是空的或者不出现。
        Map<String, String> headers = result.headers() == null ? Map.of() : result.headers();
        boolean complete =
            StringUtils.hasText(result.url())
                && result.expiresAt() != null
                && headers.entrySet().stream()
                    .allMatch(header -> header.getKey() != null && header.getValue() != null);
        if (!complete) {
            throw invalidResponse(operation);
        }
        return new DownloadUrlResult(result.url(), result.expiresAt(), Map.copyOf(headers));
    }

    private <T> T execute(String operation, Supplier<T> call) {
        NoTransaction.require("Calling the artifact service");
        T body;
        try {
            body = call.get();
        } catch (RestClientResponseException exception) {
            throw errorResponse(operation, exception);
        } catch (RestClientException exception) {
            throw noUsableResponse(operation, exception);
        }
        if (body == null) {
            throw invalidResponse(operation);
        }
        return body;
    }

    /** 制品库服务返回了 4xx 或 5xx：带有错误码时原样传递，否则当作服务不可用。 */
    private ArtifactException errorResponse(
        String operation, RestClientResponseException exception) {
        ArtifactException passedThrough = readError(exception);
        if (passedThrough != null) {
            return passedThrough;
        }
        log.warn(
            "Artifact service returned HTTP {} without an error code: operation={}",
            exception.getStatusCode().value(),
            operation);
        return unavailable(operation, null);
    }

    /**
     * 读出响应体里的错误码和消息。响应体不是制品库服务的错误响应时返回 null；这时不记录它的
     * 内容。
     */
    private ArtifactException readError(RestClientResponseException exception) {
        byte[] body = exception.getResponseBodyAsByteArray();
        if (body == null || body.length == 0) {
            return null;
        }
        JsonNode error;
        try {
            error = objectMapper.readTree(body);
        } catch (IOException notJson) {
            return null;
        }
        JsonNode code = error == null ? null : error.get("code");
        if (code == null
            || !code.isTextual()
            || !code.asText().startsWith(ArtifactErrorCodes.PREFIX)) {
            return null;
        }
        JsonNode message = error.get("message");
        String text =
            message != null && message.isTextual() && StringUtils.hasText(message.asText())
                ? message.asText()
                : "Artifact service returned " + code.asText();
        return new ArtifactException(exception.getStatusCode(), code.asText(), text);
    }

    /** 没有拿到可用的响应：连接失败、超时，或者收到的响应读不出来。 */
    private ArtifactException noUsableResponse(String operation, RestClientException exception) {
        if (exception instanceof ResourceAccessException) {
            // 连接失败或超时：没有收到响应，异常消息里只有请求地址和原因。
            log.warn(
                "Artifact service is unreachable: operation={}, cause={}",
                operation,
                exception.getMessage());
            return unavailable(operation, exception);
        }
        // 收到了响应但读不出来。异常消息可能带着响应内容，所以只记录异常类型，也不保留它。
        log.warn(
            "Artifact service returned an unreadable response: operation={}, exception={}",
            operation,
            exception.getClass().getName());
        return unavailable(operation, null);
    }

    /** 响应是 2xx，但缺少必需的字段。 */
    private ArtifactException invalidResponse(String operation) {
        log.warn("Artifact service returned an incomplete response: operation={}", operation);
        return unavailable(operation, null);
    }

    private static ArtifactException unavailable(String operation, Throwable cause) {
        return new ArtifactException(
            HttpStatus.SERVICE_UNAVAILABLE,
            ArtifactErrorCodes.SERVICE_UNAVAILABLE,
            "Artifact service is unavailable: failed to " + operation,
            cause);
    }

    private static String withUploadName(String template, String uploadName) {
        return StringUtils.hasText(uploadName) ? template + "&uploadName={uploadName}" : template;
    }

    /** 响应里的制品库就是请求的那一个，并且名称和类型都在。 */
    private static boolean isRepository(ArtifactRepositoryRef repository, String repositoryId) {
        return repository != null
            && repositoryId.equals(repository.id())
            && !anyBlank(repository.name(), repository.type());
    }

    private static boolean anyBlank(String... values) {
        for (String value : values) {
            if (!StringUtils.hasText(value)) {
                return true;
            }
        }
        return false;
    }
}
