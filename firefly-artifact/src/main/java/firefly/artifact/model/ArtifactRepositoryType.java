package firefly.artifact.model;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * 制品库类型。新建制品库时指定，之后不可修改；每个值带着自己的文件规则。
 *
 * <ul>
 *   <li>JAVA、PYTHON 只按扩展名判断，不检查文件内容。
 *   <li>GOLANG 的二进制没有扩展名可看，所以要求文件以 ELF 文件头开头。
 * </ul>
 */
public enum ArtifactRepositoryType {

    /** jar 包、war 包。 */
    JAVA(List.of("jar", "war"), false),

    /** 编译好的可执行文件：文件名不带扩展名，内容以 ELF 文件头开头。 */
    GOLANG(List.of(), true),

    /** 源码包，或应用目录打成的压缩包。 */
    PYTHON(List.of("tar.gz", "zip"), false);

    /** 允许的扩展名，不带开头的点；只认小写。 */
    private final List<String> extensions;

    private final boolean elfHeaderRequired;

    ArtifactRepositoryType(List<String> extensions, boolean elfHeaderRequired) {
        this.extensions = extensions;
        this.elfHeaderRequired = elfHeaderRequired;
    }

    public List<String> getExtensions() {
        return extensions;
    }

    /** 这个类型的文件是否带扩展名。 */
    public boolean hasExtensions() {
        return !extensions.isEmpty();
    }

    /** 上传时是否要检查文件开头的 ELF 魔数。 */
    public boolean isElfHeaderRequired() {
        return elfHeaderRequired;
    }

    /**
     * 在这个类型允许的扩展名里找出文件名结尾的那一个，返回值不带开头的点。
     *
     * <p>{@code .tar.gz} 整体算一个扩展名；区分大小写，{@code .JAR} 不算。有多个都匹配时取
     * 最长的那个。
     */
    public Optional<String> matchExtension(String fileName) {
        return extensions.stream()
            .filter(extension -> fileName.endsWith("." + extension))
            .max(Comparator.comparingInt(String::length));
    }

    /** 按名称解析，区分大小写；名称未知或为空时返回空。 */
    public static Optional<ArtifactRepositoryType> parse(String value) {
        for (ArtifactRepositoryType type : values()) {
            if (type.name().equals(value)) {
                return Optional.of(type);
            }
        }
        return Optional.empty();
    }
}
