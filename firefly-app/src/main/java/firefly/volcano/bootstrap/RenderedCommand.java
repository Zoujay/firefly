package firefly.volcano.bootstrap;

/**
 * 渲染好的命令。
 *
 * @param content Base64 编码之后的命令正文。里面有部署脚本和预签名地址，不能写进日志、数据库和
 *     Kafka，所以 toString() 不输出它
 */
public record RenderedCommand(String content) {

    @Override
    public String toString() {
        return "RenderedCommand[content=<redacted>, length=" + content.length() + "]";
    }
}
