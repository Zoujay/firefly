package firefly.volcano.bootstrap;

import firefly.volcano.model.ArtifactHandling;

import lombok.Builder;

import java.util.Map;

/**
 * 渲染一次部署的命令需要的全部内容。
 *
 * @param releaseId 目标机上的发布目录名
 * @param targetName 按 FILE 处理时，发布目录里那个文件的名字
 * @param executable 按 FILE 处理时，是否加上可执行权限
 * @param sizeBytes 所选制品的大小，目标机下载之后按它核对
 * @param downloadUrl 预签名地址，所以 toString() 不输出它
 * @param downloadHeaders 下载时必须带上的请求头
 * @param timeoutSeconds 整条命令的超时；下载和部署脚本的时间上限由它减去已经用掉的时间和 10 秒得出
 */
@Builder(toBuilder = true)
public record BootstrapInput(
    String appName,
    String rootDir,
    String releaseId,
    ArtifactHandling handling,
    String targetName,
    boolean executable,
    long sizeBytes,
    String sha256,
    String artifactName,
    String artifactVersion,
    String downloadUrl,
    Map<String, String> downloadHeaders,
    String deployScript,
    long timeoutSeconds,
    int keepReleases,
    long pipelineBuildId) {

    @Override
    public String toString() {
        return "BootstrapInput[appName="
            + appName
            + ", releaseId="
            + releaseId
            + ", artifactName="
            + artifactName
            + ", downloadUrl=<redacted>, deployScript=<redacted>]";
    }
}
