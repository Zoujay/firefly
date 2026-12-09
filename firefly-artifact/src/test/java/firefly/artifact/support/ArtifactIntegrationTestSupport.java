package firefly.artifact.support;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import firefly.artifact.dao.ArtifactDao;
import firefly.artifact.dao.ArtifactRepositoryDao;
import firefly.artifact.model.ArtifactEntity;
import firefly.artifact.model.ArtifactRepositoryEntity;
import firefly.artifact.model.ArtifactRepositoryType;
import firefly.artifact.storage.ArtifactStorage;

import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

/**
 * 制品库服务集成测试的公共部分：Testcontainers MySQL，加一个假的 {@link ArtifactStorage} 和一个
 * 由测试拨动的时钟。
 *
 * <p>真正的 TosArtifactStorage 被假存储替换掉，所以测试不访问 TOS，也不需要真实的 AK/SK。
 * 所有集成测试共用同一个 Spring 上下文，每个测试开始前清空两张表、假存储，并把时钟拨回起点。
 *
 * <p>这里的测试类都不能加 {@code @Transactional}：要验证的正是"访问存储时线程上没有事务"。
 */
@SpringBootTest(
    properties = {
        "firefly.artifact.tos.access-key-id=test-access-key",
        "firefly.artifact.tos.secret-access-key=test-secret-key"
    })
@AutoConfigureMockMvc
@Import(MySqlTestcontainersConfiguration.class)
public abstract class ArtifactIntegrationTestSupport {

    protected static final String BUCKET = InMemoryArtifactStorage.DEFAULT_BUCKET;

    /** 每个测试开始时时钟所在的时刻。 */
    protected static final Instant START = Instant.parse("2026-12-08T08:00:00Z");

    @TestBean
    protected ArtifactStorage artifactStorage;

    @TestBean
    protected Clock clock;

    @Autowired
    protected MockMvc mockMvc;

    @Autowired
    protected ArtifactRepositoryDao repositoryDao;

    @Autowired
    protected ArtifactDao artifactDao;

    @Autowired
    protected ObjectMapper objectMapper;

    static ArtifactStorage artifactStorage() {
        return new InMemoryArtifactStorage();
    }

    static Clock clock() {
        return new MutableClock(START);
    }

    @BeforeEach
    void resetState() {
        storage().reset();
        ((MutableClock) clock).set(START);
        artifactDao.deleteAllInBatch();
        repositoryDao.deleteAllInBatch();
    }

    protected InMemoryArtifactStorage storage() {
        return (InMemoryArtifactStorage) artifactStorage;
    }

    /** 把时钟往后拨一秒。 */
    protected void tick() {
        ((MutableClock) clock).advance(Duration.ofSeconds(1));
    }

    /** 直接在索引里建一个制品库，不经过新建接口。 */
    protected ArtifactRepositoryEntity givenRepository(String name, ArtifactRepositoryType type) {
        LocalDateTime now = LocalDateTime.of(2026, 12, 1, 0, 0);
        return repositoryDao.saveAndFlush(
            new ArtifactRepositoryEntity()
                .setPublicId(UUID.randomUUID().toString())
                .setRepositoryName(name)
                .setDescription("")
                .setRepositoryType(type)
                .setBucketName(BUCKET)
                .setCreatedAt(now)
                .setUpdatedAt(now));
    }

    /**
     * 直接在索引里建一个制品，不经过上传接口，也不向假存储写对象。用来准备上传时间确定的制品，
     * 验证排序和"最近 N 个"。扩展名固定为 jar。
     */
    protected ArtifactEntity givenArtifact(
        ArtifactRepositoryEntity repository,
        String uploadName,
        String version,
        LocalDateTime uploadedAt) {
        String artifactName = uploadName + "-" + version + ".jar";
        return artifactDao.saveAndFlush(
            new ArtifactEntity()
                .setRepositoryId(repository.getId())
                .setArtifactName(artifactName)
                .setUploadName(uploadName)
                .setVersion(version)
                .setExtension("jar")
                .setSnapshot(version.endsWith("-SNAPSHOT"))
                .setObjectVersionId("")
                .setObjectEtag("\"indexed-only\"")
                .setSizeBytes(artifactName.length())
                .setSha256(sha256Hex(artifactName.getBytes(StandardCharsets.UTF_8)))
                .setUploadedBy("")
                .setUploadedAt(uploadedAt)
                .setCreatedAt(uploadedAt)
                .setUpdatedAt(uploadedAt));
    }

    /** 给 givenArtifact 用的上传时间：某个固定时刻之后的第几秒。 */
    protected static LocalDateTime at(int seconds) {
        return LocalDateTime.of(2026, 12, 1, 0, 0).plusSeconds(seconds);
    }

    /** 通过上传接口上传。Content-Length 由 MockMvc 按内容的长度带上。 */
    protected ResultActions upload(
        ArtifactRepositoryEntity repository, String version, String fileName, byte[] content)
        throws Exception {
        return mockMvc.perform(put(uploadUrl(repository, version, fileName)).content(content));
    }

    /** 索引里的制品；不存在时测试失败。 */
    protected ArtifactEntity artifact(ArtifactRepositoryEntity repository, String artifactName) {
        return artifactDao
            .findByRepositoryIdAndArtifactName(repository.getId(), artifactName)
            .orElseThrow(() -> new AssertionError("Artifact is not indexed: " + artifactName));
    }

    protected JsonNode json(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsByteArray());
    }

    /** 响应里 items 数组各项的 artifactName，保持顺序。 */
    protected List<String> artifactNames(MvcResult result) throws Exception {
        List<String> names = new ArrayList<>();
        for (JsonNode item : json(result).get("items")) {
            names.add(item.get("artifactName").asText());
        }
        return names;
    }

    protected static String uploadUrl(
        ArtifactRepositoryEntity repository, String version, String fileName) {
        return "/api/artifacts/repositories/"
            + repository.getPublicId()
            + "/uploads/"
            + version
            + "/"
            + fileName;
    }

    protected static String artifactsUrl(ArtifactRepositoryEntity repository) {
        return "/api/artifacts/repositories/" + repository.getPublicId() + "/artifacts";
    }

    protected static String internalUrl(ArtifactRepositoryEntity repository) {
        return "/internal/artifacts/repositories/" + repository.getPublicId();
    }

    /** 制品在假存储里的 Key。 */
    protected static String objectKey(ArtifactRepositoryEntity repository, String artifactName) {
        return repository.getRepositoryName() + "/" + artifactName;
    }

    protected static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    protected static String sha256Hex(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is not available", exception);
        }
    }

    /** 一个以 ELF 魔数开头的假二进制。 */
    protected static byte[] elfBinary(String body) {
        byte[] tail = body.getBytes(StandardCharsets.UTF_8);
        byte[] content = new byte[4 + tail.length];
        content[0] = 0x7F;
        content[1] = 'E';
        content[2] = 'L';
        content[3] = 'F';
        System.arraycopy(tail, 0, content, 4, tail.length);
        return content;
    }
}
