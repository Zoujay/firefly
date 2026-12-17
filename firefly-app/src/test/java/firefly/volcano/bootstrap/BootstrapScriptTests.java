package firefly.volcano.bootstrap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import firefly.volcano.model.ArtifactHandling;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.Testcontainers;
import org.testcontainers.containers.Container.ExecResult;
import org.testcontainers.containers.ExecConfig;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.images.builder.Transferable;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 在一个 Linux 容器里执行渲染之后的 Bootstrap，核对退出码、输出和磁盘上的结果。
 *
 * <p>制品由测试里的 HTTP 服务提供。它和 TOS 一样要求地址里有签名，请求带着 If-Match 时核对 ETag。
 * 每个用例使用自己的应用名，互不影响。
 */
class BootstrapScriptTests {

    /** Debian 12，自带 Bootstrap 需要的全部工具。 */
    private static final String IMAGE = "buildpack-deps:bookworm";

    private static final String ROOT = "/opt/firefly";
    private static final String HOST = "host.testcontainers.internal";
    private static final String SIGNATURE = "secretsig";
    private static final String ETAG = "\"abc123\"";

    private static final BootstrapRenderer RENDERER = new BootstrapRenderer();
    private static final AtomicInteger SEQUENCE = new AtomicInteger();

    /** 路径 → 内容。 */
    private static final Map<String, byte[]> ARTIFACTS = new ConcurrentHashMap<>();

    private static final CountDownLatch FINISHED = new CountDownLatch(1);

    private static ExecutorService executor;
    private static HttpServer server;
    private static GenericContainer<?> target;

    @BeforeAll
    static void start() throws Exception {
        executor = Executors.newVirtualThreadPerTaskExecutor();
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(executor);
        server.createContext("/", BootstrapScriptTests::serve);
        server.start();
        Testcontainers.exposeHostPorts(server.getAddress().getPort());
        target =
            new GenericContainer<>(IMAGE)
                // 和真实的机器一样由 init 回收已经结束的进程，否则它们看起来一直都在。
                .withCreateContainerCmdModifier(command -> command.getHostConfig().withInit(true))
                .withCommand("sleep", "infinity");
        target.start();

        byte[] jar = new byte[4096];
        new Random(1).nextBytes(jar);
        ARTIFACTS.put("/order-service-1.8.2.jar", jar);
        ARTIFACTS.put("/moved/order-service-1.8.2.jar", jar);
        ARTIFACTS.put("/stalled/order-service-1.8.2.jar", jar);
        ARTIFACTS.put("/report-job-1.0.0.zip", zip("app/main.py", "print('hi')\n"));
        ARTIFACTS.put("/duplicates-1.0.0.zip", zipWithDuplicates());
        ARTIFACTS.put("/report-job-1.0.0.tar.gz", tarGz());
        ARTIFACTS.put("/modes-1.0.0.tar.gz", tarGzWithOpenModes());
    }

    @AfterAll
    static void stop() {
        FINISHED.countDown();
        if (target != null) {
            target.stop();
        }
        server.stop(0);
        executor.close();
    }

    @Test
    void deploysAFile() throws Exception {
        BootstrapInput input = input().build();

        ExecResult result = run(input);

        assertExit(0, result);
        assertEquals(
            "deploying\nfirefly: deployed " + input.releaseId() + "\n", result.getStdout());
        assertCurrent(input);
        assertEquals("644", sh("stat -c %%a %s/current/order-service.jar", dir(input)));
        assertEquals(
            input.sha256() + "  -", sh("sha256sum < %s/current/order-service.jar", dir(input)));
        assertEquals("deploying", sh("cat %s/logs/%s.log", dir(input), input.releaseId()));
        assertEquals("", sh("ls -A %s/tmp", dir(input)), "nothing is left in tmp");
    }

    /** 没有扩展名的是 GOLANG 制品库里的二进制。 */
    @Test
    void makesABinaryExecutable() throws Exception {
        BootstrapInput input = input().targetName("gateway").executable(true).build();

        assertExit(0, run(input));

        assertEquals("755", sh("stat -c %%a %s/current/gateway", dir(input)));
    }

    /** 归档里记录的属主是打包的那台机器上的，目标机上应该是执行用户。 */
    @Test
    void unpacksATarGz() throws Exception {
        BootstrapInput input =
            input("/report-job-1.0.0.tar.gz")
                .handling(ArtifactHandling.TAR_GZ)
                .targetName("report-job.tar.gz")
                .deployScript("echo \"file=[$FIREFLY_ARTIFACT_FILE]\"\n./bin/run.sh\n")
                .build();

        ExecResult result = run(input);

        assertExit(0, result);
        assertTrue(result.getStdout().startsWith("file=[]\nrunning\n"), result.getStdout());
        assertEquals("a: 1", sh("cat %s/current/conf/app.yaml", dir(input)));
        assertEquals("0:0", sh("stat -c %%u:%%g %s/current/conf/app.yaml", dir(input)));
    }

    /** 以 root 解压时同样套用 umask，也没有 setuid；压缩包里的 ./ 不改变发布目录自己的权限。 */
    @Test
    void doesNotKeepTheModesOfATarGz() throws Exception {
        BootstrapInput input =
            input("/modes-1.0.0.tar.gz")
                .handling(ArtifactHandling.TAR_GZ)
                .targetName("modes.tar.gz")
                .build();

        assertExit(0, run(input));

        assertEquals(
            "755 .\n755 bin\n755 bin/tool",
            sh("cd %s/current/ && stat -c '%%a %%n' . bin bin/tool", dir(input)));
    }

    @Test
    void unpacksAZip() throws Exception {
        BootstrapInput input =
            input("/report-job-1.0.0.zip")
                .handling(ArtifactHandling.ZIP)
                .targetName("report-job.zip")
                .build();

        assertExit(0, run(input));

        assertEquals("print('hi')", sh("cat %s/current/app/main.py", dir(input)));
    }

    /** 压缩包里有同名的条目：以后面的为准，不停下来询问。 */
    @Test
    void takesTheLastOfDuplicateZipEntries() throws Exception {
        BootstrapInput input =
            input("/duplicates-1.0.0.zip")
                .handling(ArtifactHandling.ZIP)
                .targetName("duplicates.zip")
                .build();

        assertExit(0, run(input));

        assertEquals("second", sh("cat %s/current/conf/a.ini", dir(input)));
    }

    /** 用普通用户执行：只需要部署根目录归它。 */
    @Test
    void runsAsAnOrdinaryUser() throws Exception {
        BootstrapInput.BootstrapInputBuilder input =
            input("/report-job-1.0.0.tar.gz")
                .handling(ArtifactHandling.TAR_GZ)
                .targetName("report-job.tar.gz")
                .deployScript("id -un\n");
        sh("mkdir -p %s /srv/firefly && chown www-data /srv/firefly", ROOT);

        ExecResult denied = runAs("www-data", script(input.build()));
        ExecResult allowed =
            runAs("www-data", script(input.rootDir("/srv/firefly").build()));

        assertExit(205, denied);
        assertTrue(denied.getStdout().contains("firefly: cannot create " + ROOT + "/app-"));
        assertExit(0, allowed);
        assertTrue(allowed.getStdout().startsWith("www-data\n"), allowed.getStdout());
        assertEquals("www-data", sh("stat -c %%U /srv/firefly/*/current/conf/app.yaml"));
    }

    /** 工作目录、环境变量、标准输入和打开的文件，以及脚本的内容原样到达。 */
    @Test
    void runsTheDeployScriptInTheRelease() throws Exception {
        BootstrapInput input =
            input()
                .deployScript(
                    """
                    pwd
                    readlink -f "$FIREFLY_APP_DIR/current"
                    env | grep '^FIREFLY_' | LC_ALL=C sort
                    echo 'it'"'"'s a "quoted" line with $dollar, `backticks`, @SHA256@ and \\ 中文'
                    cat
                    [ ! -e /proc/self/fd/9 ] || echo "the lock is inherited"
                    """)
                .build();
        String release = dir(input) + "/releases/" + input.releaseId();

        ExecResult result = run(input);

        assertExit(0, result);
        assertEquals(
            List.of(
                release,
                release,
                "FIREFLY_APP_DIR=" + dir(input),
                "FIREFLY_APP_NAME=" + input.appName(),
                "FIREFLY_ARTIFACT_FILE=" + release + "/order-service.jar",
                "FIREFLY_ARTIFACT_NAME=order-service-1.8.2.jar",
                "FIREFLY_ARTIFACT_SHA256=" + input.sha256(),
                "FIREFLY_ARTIFACT_VERSION=1.8.2",
                "FIREFLY_PIPELINE_BUILD_ID=5001",
                "FIREFLY_RELEASE_DIR=" + release,
                "it's a \"quoted\" line with $dollar, `backticks`, @SHA256@ and \\ 中文",
                "firefly: deployed " + input.releaseId()),
            result.getStdout().lines().toList());
    }

    @ParameterizedTest
    @CsvSource({
        "base64, FILE",
        "curl, FILE",
        "sha256sum, FILE",
        "flock, FILE",
        "wc, FILE",
        "readlink, FILE",
        "tail, FILE",
        "timeout, FILE",
        "tar, TAR_GZ",
        "gzip, TAR_GZ",
        "unzip, ZIP"
    })
    void reportsAMissingTool(String tool, ArtifactHandling handling) throws Exception {
        BootstrapInput input = input().handling(handling).build();

        ExecResult result = withoutTools(List.of(tool), () -> run(input));

        assertExit(202, result);
        assertEquals("firefly: required tool not found: " + tool + "\n", result.getStdout());
        assertFalse(exists(dir(input)), "nothing is created");
    }

    /** 解包的工具只有归档才需要。 */
    @Test
    void doesNotNeedTheArchiveToolsForAFile() throws Exception {
        assertExit(
            0, withoutTools(List.of("tar", "gzip", "unzip"), () -> run(input().build())));
    }

    @Test
    void refusesWhileAnotherDeploymentIsRunning() throws Exception {
        BootstrapInput first = input().build();
        assertExit(0, run(first));
        sh("flock %s/.lock sleep 300 > /dev/null 2>&1 & echo $! > /tmp/holder", dir(first));
        waitUntil("! " + lockIsFree(first));

        BootstrapInput second = next(first).build();
        ExecResult result = run(second);

        assertExit(201, result);
        assertEquals(
            "firefly: another deployment of " + first.appName() + " is running on this host\n",
            result.getStdout());
        assertCurrent(first);
        assertNothingIsLeft(second);

        sh("pkill -P $(cat /tmp/holder); true");
        waitUntil(lockIsFree(first));
        assertExit(0, run(second));
        assertCurrent(second);
    }

    /**
     * 403 是签名过期或没有权限，412 是对象已经不是所选的那一个；301 不跟随，而 curl 不把它当成
     * 失败。输出里没有下载地址。
     */
    @ParameterizedTest
    @ValueSource(ints = {301, 403, 412})
    void failsWhenTheDownloadIsRefused(int status) throws Exception {
        BootstrapInput first = input().build();
        assertExit(0, run(first));
        BootstrapInput.BootstrapInputBuilder second = next(first);
        switch (status) {
            case 301 -> second.downloadUrl(url("/moved/order-service-1.8.2.jar"));
            case 403 -> second.downloadUrl(url("/order-service-1.8.2.jar") + "-expired");
            default -> second.downloadHeaders(Map.of("If-Match", "\"other\""));
        }

        ExecResult result = run(second.build());

        assertExit(203, result);
        assertTrue(
            result.getStdout().endsWith("firefly: download failed (http " + status + ")\n"),
            result.getStdout());
        assertNoAddress(result);
        assertCurrent(first);
        assertNothingIsLeft(second.build());
    }

    @Test
    void rejectsAFileOfAnotherSize() throws Exception {
        BootstrapInput first = input().build();
        assertExit(0, run(first));
        BootstrapInput second = next(first).sizeBytes(4097).build();

        ExecResult result = run(second);

        assertExit(204, result);
        assertEquals(
            "firefly: size mismatch: expected 4097, got 4096\n", result.getStdout());
        assertCurrent(first);
        assertNothingIsLeft(second);
    }

    @Test
    void rejectsAFileWithAnotherSha256() throws Exception {
        BootstrapInput first = input().build();
        assertExit(0, run(first));
        BootstrapInput second = next(first).sha256("0".repeat(64)).build();

        ExecResult result = run(second);

        assertExit(204, result);
        assertEquals(
            "firefly: sha256 mismatch: got " + first.sha256() + "\n", result.getStdout());
        assertCurrent(first);
        assertNothingIsLeft(second);
    }

    @Test
    void rejectsAnArchiveThatCannotBeUnpacked() throws Exception {
        for (ArtifactHandling handling :
            List.of(ArtifactHandling.TAR_GZ, ArtifactHandling.ZIP)) {
            BootstrapInput input = input().handling(handling).build();

            ExecResult result = run(input);

            assertExit(205, result);
            assertTrue(result.getStdout().contains("firefly: cannot unpack "));
            assertFalse(exists(dir(input) + "/current"));
            assertNothingIsLeft(input);
        }
    }

    /** 人为建了一个叫 current 的目录：不能替换它，也不能把链接放到它里面去。 */
    @Test
    void doesNotReplaceACurrentThatIsADirectory() throws Exception {
        BootstrapInput input = input().build();
        sh("mkdir -p %s/current/keep", dir(input));

        ExecResult result = run(input);

        assertExit(205, result);
        assertTrue(
            result.getStdout().endsWith("firefly: cannot switch current\n"), result.getStdout());
        assertEquals("keep", sh("ls -A %s/current", dir(input)));
        assertNothingIsLeft(input);
    }

    /** 平台把同一条命令执行了两次：第二次失败，第一次的结果不受影响。 */
    @Test
    void refusesToDeployTheSameReleaseTwice() throws Exception {
        BootstrapInput input = input().build();
        assertExit(0, run(input));

        ExecResult result = run(input);

        assertExit(205, result);
        assertEquals(
            "firefly: release already exists: " + input.releaseId() + "\n", result.getStdout());
        assertCurrent(input);
        assertTrue(exists(dir(input) + "/current/order-service.jar"));
        assertEquals("deploying", sh("cat %s/logs/%s.log", dir(input), input.releaseId()));
    }

    /** 刚切换完，还没有往下走就收到 SIGTERM：current 已经指向的发布目录不能删。 */
    @Test
    void neverRemovesTheReleaseThatCurrentPointsTo() throws Exception {
        BootstrapInput input = input().build();
        // 让切换停在改名之后、mv 返回之前。
        replaceTool(
            "mv",
            """
            /usr/bin/mv "$@" || exit
            case "$*" in *.current.new*) touch /tmp/switched; sleep 300 ;; esac
            """);
        try {
            sh("kill -- -%s", startInBackground(input, "/tmp/switched"));
            waitUntil(lockIsFree(input));
        } finally {
            restoreTool("mv");
        }

        assertCurrent(input);
        assertTrue(exists(dir(input) + "/current/order-service.jar"));
        assertEquals("", sh("ls -A %s/tmp", dir(input)));
        assertExit(0, run(next(input).build()));
    }

    @Test
    void restoresThePreviousReleaseWhenTheScriptFails() throws Exception {
        BootstrapInput first = input().build();
        assertExit(0, run(first));
        BootstrapInput second = next(first).deployScript("echo before failing\nexit 3\n").build();

        ExecResult result = run(second);

        assertExit(3, result);
        assertEquals(
            "before failing\nfirefly: deploy script exited with 3\n", result.getStdout());
        assertCurrent(first);
        // 失败的发布留在磁盘上，便于排查。
        assertTrue(exists(dir(second) + "/releases/" + second.releaseId()));
        assertTrue(exists(dir(second) + "/logs/" + second.releaseId() + ".log"));
        assertTrue(shTest(lockIsFree(second)));
    }

    /** 读输出的一方（Agent）先退出了，输出时会收到 SIGPIPE：current 仍然要指回去。 */
    @Test
    void restoresThePreviousReleaseWhenNobodyReadsTheOutput() throws Exception {
        BootstrapInput first = input().build();
        assertExit(0, run(first));
        BootstrapInput second =
            next(first)
                .deployScript("until [ -e /tmp/reader.gone ]; do sleep 0.1; done\nexit 3\n")
                .build();

        sh(
            "bash %s | { exec <&-; touch /tmp/reader.gone; }",
            copyToTarget(script(second)));

        assertCurrent(first);
        assertEquals("", sh("ls -A %s/tmp", dir(second)));
    }

    @Test
    void leavesNoCurrentWhenTheFirstDeploymentFails() throws Exception {
        BootstrapInput input = input().deployScript("exit 9\n").build();

        assertExit(9, run(input));

        assertFalse(exists(dir(input) + "/current"));
    }

    /**
     * 200~210 留给 Bootstrap 自己，部署脚本用了就换成 210，不会被误认成别的原因。124 和 137 也是
     * timeout 的退出码，没有到时间上限时是脚本自己的。
     */
    @ParameterizedTest
    @CsvSource({
        "1, 1", "124, 124", "137, 137", "199, 199", "200, 210", "206, 210", "210, 210", "211, 211",
        "255, 255"
    })
    void doesNotPassOnReservedExitCodes(int scriptExit, int expected) throws Exception {
        ExecResult result = run(input().deployScript("exit " + scriptExit + "\n").build());

        assertExit(expected, result);
        assertEquals(
            "firefly: deploy script exited with " + scriptExit + "\n", result.getStdout());
    }

    @Test
    void keepsTheLatestReleases() throws Exception {
        BootstrapInput input = input().keepReleases(2).build();
        assertExit(0, run(input));
        String oldest = input.releaseId();
        for (int i = 0; i < 3; i++) {
            input = next(input).build();
            assertExit(0, run(input));
        }

        assertCurrent(input);
        String releases = sh("ls %s/releases", dir(input));
        assertEquals(2, releases.lines().count(), releases);
        assertTrue(releases.endsWith(input.releaseId()), releases);
        assertFalse(releases.contains(oldest), releases);
        assertEquals(
            releases, sh("ls %s/logs | sed 's/\\.log$//'", dir(input)), "logs follow the releases");
    }

    /** 时钟回拨之后，新的发布按名字排在前面；正在使用的发布不能被清理掉。 */
    @Test
    void neverRemovesTheCurrentRelease() throws Exception {
        BootstrapInput newer = input().keepReleases(1).releaseId("20361217081000-1").build();
        assertExit(0, run(newer));
        BootstrapInput older = next(newer).releaseId("20261217081000-2").build();

        assertExit(0, run(older));

        assertCurrent(older);
        assertTrue(exists(dir(older) + "/current/order-service.jar"));
    }

    /** 部署脚本启动的服务继续运行，不拖住 Bootstrap，也不占着锁。 */
    @Test
    void doesNotWaitForBackgroundProcesses() throws Exception {
        BootstrapInput input =
            input().deployScript("sleep 300 &\necho $! > /tmp/service\n").build();
        long start = System.nanoTime();

        assertExit(0, run(input));

        assertTrue(secondsSince(start) < 60, "returned without waiting");
        assertTrue(shTest("kill -0 $(cat /tmp/service)"), "the service is still running");
        assertTrue(shTest(lockIsFree(input)));
        sh("kill $(cat /tmp/service)");
    }

    /**
     * Bootstrap 被终止（它自己，或者它的整个进程组），部署脚本还在执行：脚本结束之前新的部署拿不到
     * 锁，两份脚本不会同时执行；结束之后恢复正常，留在 tmp 里的内容也会清理掉。
     */
    @ParameterizedTest
    @ValueSource(strings = {"kill -9 %s", "kill -9 -- -%s", "kill -- -%s"})
    void keepsTheLockUntilTheOrphanedScriptEnds(String kill) throws Exception {
        sh("rm -f /tmp/orphan.*");
        BootstrapInput first =
            input()
                .deployScript(
                    """
                    touch /tmp/orphan.started
                    until [ -e /tmp/orphan.continue ]; do sleep 0.1; done
                    touch /tmp/orphan.done
                    """)
                .build();
        String pid = startInBackground(first, "/tmp/orphan.started");
        sh(kill, pid);
        waitUntil("! kill -0 " + pid);
        BootstrapInput second = next(first).deployScript("echo next\n").build();

        assertExit(201, run(second));
        assertFalse(exists("/tmp/orphan.done"));
        assertEquals(
            kill.contains("-9"),
            exists(dir(first) + "/tmp/" + first.releaseId()),
            "only SIGKILL leaves files in tmp");

        sh("touch /tmp/orphan.continue");
        waitUntil(lockIsFree(first));
        assertTrue(exists("/tmp/orphan.done"), "the lock is held until the script ends");
        assertExit(0, run(second));
        assertCurrent(second);
        assertEquals("", sh("ls -A %s/tmp", dir(second)));
    }

    /** 同上，但部署脚本一直不结束：到了时间上限锁也会放开。 */
    @Test
    void releasesTheLockWhenTheOrphanedScriptReachesTheTimeLimit() throws Exception {
        BootstrapInput first =
            input()
                .timeoutSeconds(20)
                .deployScript("touch /tmp/hung.started\nsleep 300\ntouch /tmp/hung.done\n")
                .build();
        sh("kill -9 %s", startInBackground(first, "/tmp/hung.started"));
        BootstrapInput second = next(first).deployScript("echo next\n").build();

        assertExit(201, run(second));

        waitUntil(lockIsFree(first));
        assertFalse(exists("/tmp/hung.done"));
        assertExit(0, run(second));
        assertCurrent(second);
    }

    /** 到了时间上限，脚本和它的子进程一起终止，然后照常收尾，赶在整条命令超时之前。 */
    @Test
    void stopsTheScriptAtTheTimeLimit() throws Exception {
        BootstrapInput first = input().build();
        assertExit(0, run(first));
        BootstrapInput second =
            next(first)
                .timeoutSeconds(15)
                .deployScript(
                    """
                    echo waiting
                    sh -c 'echo $$ > /tmp/limit.child; for _ in $(seq 600); do sleep 0.1; done'
                    echo not reached
                    """)
                .build();
        long start = System.nanoTime();

        ExecResult result = run(second);

        assertExit(206, result);
        assertTrue(secondsSince(start) < 15, "ends before the command times out");
        assertTrue(
            result
                .getStdout()
                .matches("waiting\nfirefly: deploy script was stopped after [1-5] seconds\n"),
            result.getStdout());
        assertCurrent(first);
        assertTrue(shTest("! kill -0 $(cat /tmp/limit.child)"), "the child is stopped as well");
        assertTrue(shTest(lockIsFree(second)));
    }

    /** 到了时间上限先收到 SIGTERM，脚本可以捕获它来收尾；忽略它的话，5 秒之后强制终止。 */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void letsTheScriptHandleSigterm(boolean cleansUp) throws Exception {
        String trap = cleansUp ? "trap 'echo cleaning up; exit 1' TERM" : "trap '' TERM";
        BootstrapInput input =
            input()
                .timeoutSeconds(15)
                .deployScript(trap + "\nfor _ in $(seq 600); do sleep 0.1; done\n")
                .build();
        long start = System.nanoTime();

        ExecResult result = run(input);

        assertExit(206, result);
        assertTrue(secondsSince(start) < 15, "ends before the command times out");
        assertEquals(
            cleansUp, result.getStdout().contains("cleaning up\n"), result.getStdout());
        assertFalse(exists(dir(input) + "/current"));
        assertTrue(shTest(lockIsFree(input)));
    }

    /** 切换之前时间已经用完：不去执行注定会被中途终止的脚本，current 也没有变。 */
    @Test
    void doesNotStartTheScriptWithoutTimeLeft() throws Exception {
        BootstrapInput first = input().build();
        assertExit(0, run(first));
        BootstrapInput second = next(first).timeoutSeconds(15).build();
        replaceTool("sha256sum", "sleep 6\nexec /usr/bin/sha256sum \"$@\"\n");

        ExecResult result;
        try {
            result = run(second);
        } finally {
            restoreTool("sha256sum");
        }

        assertExit(206, result);
        assertEquals(
            "firefly: no time left: the command times out after 15s\n", result.getStdout());
        assertCurrent(first);
        assertNothingIsLeft(second);
    }

    /** kill 0 影响不到 Bootstrap：照常把 current 指回去，输出也还在。 */
    @Test
    void survivesAScriptThatKillsItsProcessGroup() throws Exception {
        BootstrapInput first = input().build();
        assertExit(0, run(first));
        BootstrapInput second =
            next(first)
                .deployScript("trap 'kill 0' EXIT\nsleep 300 &\necho failing\nexit 4\n")
                .build();

        ExecResult result = run(second);

        // 退出码是 4 还是 143（SIGTERM）取决于 bash 的版本。
        assertTrue(
            result
                .getStdout()
                .matches("(?s)failing\n.*firefly: deploy script exited with (4|143)\n"),
            result.getStdout());
        assertCurrent(first);
    }

    /** 服务端停住不动：下载到了时间上限就放弃，不留下东西，也不占着锁。 */
    @Test
    void givesUpAStalledDownload() throws Exception {
        BootstrapInput input =
            input()
                .timeoutSeconds(15)
                .downloadUrl(url("/stalled/order-service-1.8.2.jar"))
                .build();
        long start = System.nanoTime();

        ExecResult result = run(input);

        assertExit(203, result);
        assertTrue(secondsSince(start) < 15, "ends before the command times out");
        assertNoAddress(result);
        assertNothingIsLeft(input);
        assertTrue(shTest(lockIsFree(input)));
    }

    /** 创建流水线时已经检查过这些值；万一绕过了检查，脚本自己也不会写到应用目录外面去。 */
    @ParameterizedTest
    @ValueSource(strings = {"app=..", "app=a/b", "app=", "root=opt", "target=../evil", "target="})
    void rejectsNamesThatLeaveTheDirectory(String parameter) throws Exception {
        String[] parts = parameter.split("=", -1);
        BootstrapInput input = input().build();
        String script =
            switch (parts[0]) {
                case "app" -> script(input.toBuilder().appName(parts[1]).build());
                case "root" -> script(input.toBuilder().rootDir(parts[1]).build());
                default ->
                    script(input)
                        .replace(
                            "TARGET_NAME=\"$(b64 '" + base64("order-service.jar") + "')\"",
                            "TARGET_NAME=\"$(b64 '" + base64(parts[1]) + "')\"");
            };
        assertNotEquals(script(input), script);
        String before = sh("find /opt | LC_ALL=C sort");

        ExecResult result = run(script);

        assertExit(205, result);
        assertEquals("firefly: invalid bootstrap parameters\n", result.getStdout());
        assertEquals(before, sh("find /opt | LC_ALL=C sort"), "nothing is created");
    }

    /** 云助手只保留输出的一部分，所以只打印末尾；完整的日志在磁盘上。 */
    @Test
    void printsOnlyTheEndOfALongOutput() throws Exception {
        BootstrapInput input =
            input().deployScript("seq -f 'line %06g' 1 5000\necho the end\n").build();

        ExecResult result = run(input);

        assertExit(0, result);
        String lastLine = "firefly: deployed " + input.releaseId() + "\n";
        assertEquals(8192 + lastLine.length(), result.getStdout().length());
        assertTrue(result.getStdout().endsWith("line 005000\nthe end\n" + lastLine));
        assertEquals(
            "5001", sh("wc -l < %s/logs/%s.log", dir(input), input.releaseId()));
    }

    private static BootstrapInput.BootstrapInputBuilder input() throws Exception {
        return input("/order-service-1.8.2.jar");
    }

    /** 一个新的应用的第一次部署。 */
    private static BootstrapInput.BootstrapInputBuilder input(String path) throws Exception {
        byte[] artifact = ARTIFACTS.get(path);
        String name = path.substring(1);
        return BootstrapInput.builder()
            .appName("app-" + SEQUENCE.incrementAndGet())
            .rootDir(ROOT)
            .releaseId(nextReleaseId())
            .handling(ArtifactHandling.FILE)
            .targetName("order-service.jar")
            .sizeBytes(artifact.length)
            .sha256(
                HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(artifact)))
            .artifactName(name)
            .artifactVersion("1.8.2")
            .downloadUrl(url(path))
            .downloadHeaders(Map.of("If-Match", ETAG))
            .deployScript("echo deploying\n")
            .timeoutSeconds(120)
            .keepReleases(5)
            .pipelineBuildId(5001);
    }

    /** 同一个应用的下一次部署。 */
    private static BootstrapInput.BootstrapInputBuilder next(BootstrapInput previous) {
        return previous.toBuilder().releaseId(nextReleaseId());
    }

    private static String nextReleaseId() {
        int sequence = SEQUENCE.incrementAndGet();
        return "20261217%06d-%d".formatted(sequence, sequence);
    }

    private static String url(String path) {
        return "http://%s:%d%s?X-Tos-Expires=600&X-Tos-Signature=%s"
            .formatted(HOST, server.getAddress().getPort(), path, SIGNATURE);
    }

    private static String dir(BootstrapInput input) {
        return input.rootDir() + "/" + input.appName();
    }

    /** 目标机上实际执行的脚本，也就是云助手把命令内容解码之后的样子。 */
    private static String script(BootstrapInput input) {
        return new String(
            Base64.getDecoder().decode(RENDERER.render(input).content()), StandardCharsets.UTF_8);
    }

    private static ExecResult run(BootstrapInput input) throws Exception {
        return run(script(input));
    }

    private static ExecResult run(String script) throws Exception {
        return runAs("root", script);
    }

    /** 标准输入里有内容：Agent 给的标准输入是什么样的不确定，部署脚本不应该读到它。 */
    private static ExecResult runAs(String user, String script) throws Exception {
        String command = "exec bash " + copyToTarget(script) + " <<< 'the input of the agent'";
        return target.execInContainer(
            ExecConfig.builder()
                .user(user)
                .command(new String[] {"bash", "-c", command})
                .build());
    }

    private static String copyToTarget(String script) {
        String path = "/tmp/bootstrap-" + SEQUENCE.incrementAndGet() + ".sh";
        target.copyFileToContainer(Transferable.of(script, 0644), path);
        return path;
    }

    /**
     * 在一个新的进程组里后台执行，等 startedFile 出现再返回。
     *
     * @return Bootstrap 的进程号，也是它的进程组号
     */
    private static String startInBackground(BootstrapInput input, String startedFile)
        throws Exception {
        String pid =
            sh("setsid bash %s > /dev/null 2>&1 & echo $!", copyToTarget(script(input)));
        waitUntil("[ -e " + startedFile + " ]");
        return pid;
    }

    /** 用一段脚本代替工具：/usr/local/sbin 在 Bootstrap 的 PATH 里排在最前面。 */
    private static void replaceTool(String tool, String script) {
        target.copyFileToContainer(
            Transferable.of("#!/bin/bash\n" + script, 0755), "/usr/local/sbin/" + tool);
    }

    private static void restoreTool(String tool) throws Exception {
        sh("rm /usr/local/sbin/%s", tool);
    }

    /** 把工具暂时移走。 */
    private static ExecResult withoutTools(List<String> tools, Command command) throws Exception {
        for (String tool : tools) {
            sh("mv /usr/bin/%s /usr/bin/%s.hidden", tool, tool);
        }
        try {
            return command.run();
        } finally {
            for (String tool : tools) {
                sh("mv /usr/bin/%s.hidden /usr/bin/%s", tool, tool);
            }
        }
    }

    private static String lockIsFree(BootstrapInput input) {
        return "flock -n " + dir(input) + "/.lock true";
    }

    private static boolean exists(String path) throws Exception {
        // 指向不存在的文件的链接也算存在。
        return shTest("[ -e " + path + " ] || [ -L " + path + " ]");
    }

    private static boolean shTest(String condition) throws Exception {
        return target.execInContainer("bash", "-c", condition).getExitCode() == 0;
    }

    private static void waitUntil(String condition) throws Exception {
        assertTrue(
            shTest(
                "for _ in $(seq 1 600); do { "
                    + condition
                    + "; } && exit 0; sleep 0.1; done; exit 1"),
            "timed out waiting for: " + condition);
    }

    private static String sh(String format, Object... arguments) throws Exception {
        String command = format.formatted(arguments);
        ExecResult result = target.execInContainer("bash", "-c", command);
        assertEquals(0, result.getExitCode(), command + ": " + result.getStderr());
        return result.getStdout().stripTrailing();
    }

    private static void assertExit(int expected, ExecResult result) {
        assertEquals(expected, result.getExitCode(), result.getStdout());
        assertEquals("", result.getStderr(), "everything goes to the standard output");
    }

    private static void assertCurrent(BootstrapInput input) throws Exception {
        assertEquals(
            "releases/" + input.releaseId(), sh("readlink %s/current", dir(input)));
    }

    private static void assertNothingIsLeft(BootstrapInput input) throws Exception {
        assertFalse(exists(dir(input) + "/releases/" + input.releaseId()));
        assertFalse(exists(dir(input) + "/logs/" + input.releaseId() + ".log"));
        assertFalse(exists(dir(input) + "/tmp/" + input.releaseId()));
        assertFalse(exists(dir(input) + "/.current.new"));
    }

    private static void assertNoAddress(ExecResult result) {
        assertFalse(result.getStdout().contains(SIGNATURE), result.getStdout());
        assertFalse(result.getStdout().contains("X-Tos-"), result.getStdout());
        assertFalse(result.getStdout().contains(HOST), result.getStdout());
    }

    private static long secondsSince(long start) {
        return TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - start);
    }

    private static String base64(String value) {
        return Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    private static void serve(HttpExchange exchange) throws IOException {
        try (exchange) {
            String path = exchange.getRequestURI().getPath();
            String query = exchange.getRequestURI().getRawQuery();
            String ifMatch = exchange.getRequestHeaders().getFirst("If-Match");
            if (query == null || !query.endsWith("X-Tos-Signature=" + SIGNATURE)) {
                refuse(exchange, 403);
            } else if (ifMatch != null && !ifMatch.equals(ETAG)) {
                refuse(exchange, 412);
            } else if (path.startsWith("/moved/")) {
                exchange.getResponseHeaders().add("Location", path.substring("/moved".length()));
                refuse(exchange, 301);
            } else {
                byte[] content = ARTIFACTS.get(path);
                exchange.sendResponseHeaders(200, content.length);
                if (path.startsWith("/stalled/")) {
                    // 停得比测试允许的时间久，但不是永远：下载没有时间上限时，测试会失败，而不是
                    // 一直挂着。
                    FINISHED.await(90, TimeUnit.SECONDS);
                }
                exchange.getResponseBody().write(content);
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
    }

    /** 与 TOS 一样带着响应体，里面可能有请求的信息；它不应该出现在命令的输出里。 */
    private static void refuse(HttpExchange exchange, int status) throws IOException {
        byte[] body =
            ("<Error>" + exchange.getRequestURI() + "</Error>").getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, body.length);
        exchange.getResponseBody().write(body);
    }

    /** 参数依次是条目的名字和内容。 */
    private static byte[] zip(String... entries) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            for (int i = 0; i < entries.length; i += 2) {
                zip.putNextEntry(new ZipEntry(entries[i]));
                zip.write(entries[i + 1].getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    /** ZipOutputStream 不允许重名，所以先用长度相同的另一个名字，写完再改掉。 */
    private static byte[] zipWithDuplicates() throws IOException {
        byte[] zip = zip("conf/a.ini", "first", "conf/b.ini", "second");
        return new String(zip, StandardCharsets.ISO_8859_1)
            .replace("conf/b.ini", "conf/a.ini")
            .getBytes(StandardCharsets.ISO_8859_1);
    }

    /** 用容器里的 tar 打包，属主写成另一个用户。 */
    private static byte[] tarGz() throws Exception {
        sh(
            """
            mkdir -p /tmp/tar/bin /tmp/tar/conf
            printf '#!/bin/sh\\necho running\\n' > /tmp/tar/bin/run.sh
            chmod 755 /tmp/tar/bin/run.sh
            echo 'a: 1' > /tmp/tar/conf/app.yaml
            tar --owner=4242 --group=4242 -czf /tmp/report-job.tar.gz -C /tmp/tar bin conf
            """);
        return target.copyFileFromContainer("/tmp/report-job.tar.gz", InputStream::readAllBytes);
    }

    /** 有 setuid 的文件、谁都能写的目录，以及权限是 700 的 ./（打包 mktemp -d 建的目录会这样）。 */
    private static byte[] tarGzWithOpenModes() throws Exception {
        sh(
            """
            mkdir -p /tmp/modes/bin
            touch /tmp/modes/bin/tool
            chmod 4777 /tmp/modes/bin/tool
            chmod 777 /tmp/modes/bin
            chmod 700 /tmp/modes
            tar -czf /tmp/modes.tar.gz -C /tmp/modes .
            """);
        return target.copyFileFromContainer("/tmp/modes.tar.gz", InputStream::readAllBytes);
    }

    @FunctionalInterface
    private interface Command {

        ExecResult run() throws Exception;
    }
}
