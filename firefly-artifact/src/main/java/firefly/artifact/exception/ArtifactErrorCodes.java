package firefly.artifact.exception;

/** 制品库服务返回的全部错误码。流水线服务会把它们原样交给自己的调用方。 */
public final class ArtifactErrorCodes {

    public static final String REPOSITORY_NOT_FOUND = "ARTIFACT_REPOSITORY_NOT_FOUND";
    public static final String REPOSITORY_INVALID = "ARTIFACT_REPOSITORY_INVALID";
    public static final String REPOSITORY_NAME_EXISTS = "ARTIFACT_REPOSITORY_NAME_EXISTS";
    public static final String REPOSITORY_NOT_EMPTY = "ARTIFACT_REPOSITORY_NOT_EMPTY";
    public static final String BUCKET_NOT_FOUND = "ARTIFACT_BUCKET_NOT_FOUND";
    public static final String BUCKET_REGION_MISMATCH = "ARTIFACT_BUCKET_REGION_MISMATCH";
    public static final String BUCKET_CHECK_FAILED = "ARTIFACT_BUCKET_CHECK_FAILED";
    public static final String NAME_INVALID = "ARTIFACT_NAME_INVALID";
    public static final String FILE_TYPE_NOT_ALLOWED = "ARTIFACT_FILE_TYPE_NOT_ALLOWED";
    public static final String LENGTH_REQUIRED = "ARTIFACT_LENGTH_REQUIRED";
    public static final String TOO_LARGE = "ARTIFACT_TOO_LARGE";
    public static final String UPLOAD_BUSY = "ARTIFACT_UPLOAD_BUSY";
    public static final String ALREADY_EXISTS = "ARTIFACT_ALREADY_EXISTS";
    public static final String NAME_CONFLICT = "ARTIFACT_NAME_CONFLICT";
    public static final String UPLOAD_INCOMPLETE = "ARTIFACT_UPLOAD_INCOMPLETE";
    public static final String CHECKSUM_MISMATCH = "ARTIFACT_CHECKSUM_MISMATCH";
    public static final String STORAGE_FAILED = "ARTIFACT_STORAGE_FAILED";
    public static final String NOT_FOUND = "ARTIFACT_NOT_FOUND";
    public static final String SELECTION_NOT_ALLOWED = "ARTIFACT_SELECTION_NOT_ALLOWED";
    public static final String SELECTION_OUT_OF_RANGE = "ARTIFACT_SELECTION_OUT_OF_RANGE";
    public static final String OVERWRITTEN = "ARTIFACT_OVERWRITTEN";
    public static final String OBJECT_MISSING = "ARTIFACT_OBJECT_MISSING";
    public static final String OBJECT_CHANGED = "ARTIFACT_OBJECT_CHANGED";

    private ArtifactErrorCodes() {
    }
}
