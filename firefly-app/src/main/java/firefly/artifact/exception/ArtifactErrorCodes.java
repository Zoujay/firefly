package firefly.artifact.exception;

/**
 * 流水线服务自己会产生的制品错误码。
 *
 * <p>制品库服务返回的错误码不在这里一一列出：它们由 ArtifactServiceClient 原样传递。下面后四个
 * 与制品库服务的同名错误码含义相同，用在不必发起远程调用就能判断的情况。
 */
public final class ArtifactErrorCodes {

    /** 制品库服务返回的错误码都以它开头。 */
    public static final String PREFIX = "ARTIFACT_";

    public static final String SELECTION_REQUIRED = "ARTIFACT_SELECTION_REQUIRED";
    public static final String SELECTION_INVALID = "ARTIFACT_SELECTION_INVALID";
    public static final String AUTOMATIC_TRIGGER_UNSUPPORTED =
        "ARTIFACT_AUTOMATIC_TRIGGER_UNSUPPORTED";
    public static final String SERVICE_UNAVAILABLE = "ARTIFACT_SERVICE_UNAVAILABLE";

    public static final String REPOSITORY_INVALID = "ARTIFACT_REPOSITORY_INVALID";
    public static final String REPOSITORY_NOT_FOUND = "ARTIFACT_REPOSITORY_NOT_FOUND";
    public static final String NAME_INVALID = "ARTIFACT_NAME_INVALID";
    public static final String NOT_FOUND = "ARTIFACT_NOT_FOUND";

    private ArtifactErrorCodes() {
    }
}
