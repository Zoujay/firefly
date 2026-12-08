package firefly.artifact.service;

import firefly.artifact.exception.ArtifactErrorCodes;
import firefly.artifact.exception.ArtifactException;
import firefly.artifact.model.ArtifactRepositoryType;

import org.springframework.http.HttpStatus;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 制品名的规则：由制品库类型、版本和上传的文件名得出上传名、制品名和是否 SNAPSHOT。
 *
 * <p>这个类不访问数据库和存储。对象 Key 也在这里拼：它只由制品库名和通过校验的制品名组成，
 * 不接受调用方直接指定。
 */
public final class ArtifactNaming {

    public static final int MAX_VERSION_LENGTH = 64;
    public static final int MAX_FILE_NAME_LENGTH = 255;
    public static final int MAX_UPLOAD_NAME_LENGTH = 128;
    public static final int MAX_ARTIFACT_NAME_LENGTH = 255;

    static final String SNAPSHOT_SUFFIX = "-SNAPSHOT";

    /** 版本、文件名、上传名和制品名共用的字符集。它不含 /、空白和控制字符。 */
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]*");

    private ArtifactNaming() {
    }

    /**
     * 校验路径里的 version 和 fileName。这一步不需要知道制品库类型，所以可以在读取制品库之前做。
     */
    public static void validateFields(String version, String fileName) {
        if (!isName(version, MAX_VERSION_LENGTH)) {
            throw invalidName(
                "version must be 1-64 characters of [A-Za-z0-9._-], start with a letter or digit"
                    + " and must not contain '..'");
        }
        if (!isName(fileName, MAX_FILE_NAME_LENGTH)) {
            throw invalidName(
                "fileName must be 1-255 characters of [A-Za-z0-9._-], start with a letter or"
                    + " digit and must not contain '..'");
        }
        // 避免把 1.9.0-snapshot 传成一个再也不能覆盖的正式版本。
        if (version.toLowerCase(Locale.ROOT).contains("snapshot")
            && !version.endsWith(SNAPSHOT_SUFFIX)) {
            throw invalidName(
                "a version that mentions snapshot must end with exactly '-SNAPSHOT' in upper"
                    + " case");
        }
    }

    /** 按制品库类型得出这次上传对应的制品。 */
    public static ArtifactName resolve(
        ArtifactRepositoryType type, String version, String fileName) {
        validateFields(version, fileName);

        // 1. 取扩展名。GOLANG 库没有扩展名，整个文件名进入下一步。
        String extension = "";
        String baseName = fileName;
        if (type.hasExtensions()) {
            extension =
                type.matchExtension(fileName)
                    .orElseThrow(
                        () ->
                            fileTypeNotAllowed(
                                type
                                    + " repositories only accept files ending with "
                                    + describeExtensions(type)));
            baseName = fileName.substring(0, fileName.length() - extension.length() - 1);
        }

        // 2. 取上传名。构建工具产出的文件名往往已经带版本号，去掉之后不会重复拼一次。
        String uploadName = baseName;
        String versionSuffix = "-" + version;
        if (uploadName.endsWith(versionSuffix)) {
            uploadName = uploadName.substring(0, uploadName.length() - versionSuffix.length());
        }
        if (!type.hasExtensions() && uploadName.contains(".")) {
            throw fileTypeNotAllowed(
                type + " repositories only accept binaries whose file name has no extension");
        }
        if (!isName(uploadName, MAX_UPLOAD_NAME_LENGTH)) {
            throw invalidName(
                "the upload name derived from fileName must be 1-128 characters of"
                    + " [A-Za-z0-9._-] and start with a letter or digit");
        }

        // 3. 拼制品名。
        String artifactName = uploadName + versionSuffix;
        if (!extension.isEmpty()) {
            artifactName = artifactName + "." + extension;
        }

        // 4. 判断 SNAPSHOT，区分大小写。
        return new ArtifactName(
            uploadName, version, extension, artifactName, version.endsWith(SNAPSHOT_SUFFIX));
    }

    /** 给定的字符串是否可能是一个上传名（只看长度和字符集）。 */
    public static boolean isValidUploadName(String uploadName) {
        return isName(uploadName, MAX_UPLOAD_NAME_LENGTH);
    }

    /** 给定的字符串是否可能是一个制品名（只看长度和字符集）。 */
    public static boolean isValidArtifactName(String artifactName) {
        return isName(artifactName, MAX_ARTIFACT_NAME_LENGTH);
    }

    /** 制品在 Bucket 里的位置：{@code <制品库名>/<制品名>}。 */
    public static String objectKey(String repositoryName, String artifactName) {
        return repositoryName + "/" + artifactName;
    }

    private static boolean isName(String value, int maxLength) {
        return value != null
            && !value.isEmpty()
            && value.length() <= maxLength
            && NAME.matcher(value).matches()
            && !value.contains("..");
    }

    private static String describeExtensions(ArtifactRepositoryType type) {
        return String.join(
            " or ", type.getExtensions().stream().map(extension -> "." + extension).toList());
    }

    private static ArtifactException invalidName(String message) {
        return new ArtifactException(
            HttpStatus.BAD_REQUEST, ArtifactErrorCodes.NAME_INVALID, message);
    }

    private static ArtifactException fileTypeNotAllowed(String message) {
        return new ArtifactException(
            HttpStatus.BAD_REQUEST, ArtifactErrorCodes.FILE_TYPE_NOT_ALLOWED, message);
    }
}
