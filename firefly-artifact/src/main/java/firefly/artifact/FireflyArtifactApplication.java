package firefly.artifact;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * 制品库服务的启动入口。
 *
 * <p>它是一个独立的进程：有自己的配置文件、端口和数据库表，不依赖流水线服务（firefly-app），
 * 也是唯一访问 TOS 的一方。
 */
@SpringBootApplication
public class FireflyArtifactApplication {

    public static void main(String[] args) {
        SpringApplication.run(FireflyArtifactApplication.class, args);
    }
}
