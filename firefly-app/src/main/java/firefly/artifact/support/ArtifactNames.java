package firefly.artifact.support;

import java.util.regex.Pattern;

/**
 * 流水线服务在调用制品库服务之前对几个名称做的格式检查（只看长度和字符集）。
 *
 * <p>规则与制品库服务相同。先在这里挡住格式不对的值有两个用处：这些值会被拼进请求路径，含有
 * {@code /} 之类字符的值根本到不了制品库服务的接口；另外，不可能存在的名称不必发起一次远程
 * 调用就能回答。
 */
public final class ArtifactNames {

    public static final int MAX_REPOSITORY_ID_LENGTH = 64;
    public static final int MAX_UPLOAD_NAME_LENGTH = 128;
    public static final int MAX_ARTIFACT_NAME_LENGTH = 255;

    /** 制品库的 public_id 由制品库服务生成（目前是 UUID），这里只要求它是一段安全的标识。 */
    private static final Pattern REPOSITORY_ID = Pattern.compile("[A-Za-z0-9_-]+");

    /** 上传名和制品名共用的字符集。它不含 /、空白和控制字符。 */
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]*");

    private ArtifactNames() {
    }

    /** 给定的字符串是否可能是一个制品库的 public_id。 */
    public static boolean isRepositoryId(String value) {
        return value != null
            && !value.isEmpty()
            && value.length() <= MAX_REPOSITORY_ID_LENGTH
            && REPOSITORY_ID.matcher(value).matches();
    }

    /** 给定的字符串是否可能是一个上传名。 */
    public static boolean isUploadName(String value) {
        return isName(value, MAX_UPLOAD_NAME_LENGTH);
    }

    /** 给定的字符串是否可能是一个制品名。 */
    public static boolean isArtifactName(String value) {
        return isName(value, MAX_ARTIFACT_NAME_LENGTH);
    }

    private static boolean isName(String value, int maxLength) {
        return value != null
            && !value.isEmpty()
            && value.length() <= maxLength
            && NAME.matcher(value).matches()
            && !value.contains("..");
    }
}
