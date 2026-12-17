package firefly.volcano.model;

/** 制品在目标机上怎样放进发布目录。制品库只给出扩展名，怎么处理由部署插件决定。 */
public enum ArtifactHandling {
    /** 用 tar 解压到发布目录。 */
    TAR_GZ,
    /** 用 unzip 解压到发布目录。 */
    ZIP,
    /** 作为单个文件放进发布目录。war 虽然是 ZIP 格式，也按单个文件处理。 */
    FILE;

    /**
     * @param extension 不带开头的点；没有扩展名时是空字符串
     */
    public static ArtifactHandling ofExtension(String extension) {
        return switch (extension) {
            case "tar.gz" -> TAR_GZ;
            case "zip" -> ZIP;
            default -> FILE;
        };
    }
}
