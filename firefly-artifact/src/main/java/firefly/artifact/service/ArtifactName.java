package firefly.artifact.service;

/**
 * {@link ArtifactNaming} 的结果：一次上传对应的制品是什么。
 *
 * @param uploadName 上传的文件名去掉扩展名（和末尾的版本号）之后的部分
 * @param version 上传时指定的版本号
 * @param extension 不带开头的点；GOLANG 库的二进制没有扩展名，是空字符串
 * @param artifactName 制品名，在制品库内唯一
 * @param snapshot 版本号是否以 -SNAPSHOT 结尾；只有 SNAPSHOT 可以覆盖
 */
public record ArtifactName(
    String uploadName, String version, String extension, String artifactName, boolean snapshot) {

}
