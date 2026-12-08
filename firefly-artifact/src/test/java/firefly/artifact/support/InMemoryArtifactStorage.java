package firefly.artifact.support;

import firefly.artifact.storage.ArtifactStorage;
import firefly.artifact.storage.ArtifactStorageException;
import firefly.artifact.storage.BucketCheckResult;
import firefly.artifact.storage.ObjectMetadata;
import firefly.artifact.storage.PresignedDownload;
import firefly.artifact.storage.StoredObject;

import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 测试用的假存储：对象放在内存里，行为可以按测试的需要调整。
 *
 * <p>它还记录每次调用发生时线程上有没有数据库事务或绑定的连接，用来验证"访问存储都在事务之外"。
 */
public class InMemoryArtifactStorage implements ArtifactStorage {

    public static final String DEFAULT_BUCKET = "firefly-artifacts";

    /** 存在假存储里的一个对象。 */
    public record StoredBlob(byte[] content, String etag, String versionId) {

    }

    private final Set<String> buckets = ConcurrentHashMap.newKeySet();
    private final Set<String> bucketsInOtherRegion = ConcurrentHashMap.newKeySet();
    private final Set<String> versionedBuckets = ConcurrentHashMap.newKeySet();
    private final Map<String, StoredBlob> currentObjects = new ConcurrentHashMap<>();
    private final Map<String, StoredBlob> objectVersions = new ConcurrentHashMap<>();
    private final List<String> callsInsideTransaction = new CopyOnWriteArrayList<>();
    private final AtomicInteger checkBucketCalls = new AtomicInteger();
    private final AtomicInteger putCalls = new AtomicInteger();
    private final AtomicInteger headObjectCalls = new AtomicInteger();
    private final AtomicInteger presignCalls = new AtomicInteger();
    private final AtomicInteger versionCounter = new AtomicInteger();
    private volatile boolean failBucketCheck;
    private volatile boolean failPut;
    private volatile boolean failHeadObject;
    private volatile CountDownLatch putStarted;
    private volatile CountDownLatch putGate;

    public InMemoryArtifactStorage() {
        reset();
    }

    /** 回到初始状态：只有一个空的默认 Bucket，没有任何故障。 */
    public void reset() {
        releasePuts();
        buckets.clear();
        bucketsInOtherRegion.clear();
        versionedBuckets.clear();
        currentObjects.clear();
        objectVersions.clear();
        callsInsideTransaction.clear();
        checkBucketCalls.set(0);
        putCalls.set(0);
        headObjectCalls.set(0);
        presignCalls.set(0);
        versionCounter.set(0);
        failBucketCheck = false;
        failPut = false;
        failHeadObject = false;
        buckets.add(DEFAULT_BUCKET);
    }

    // ---- ArtifactStorage ----

    @Override
    public BucketCheckResult checkBucket(String bucket) {
        recordCall("checkBucket");
        checkBucketCalls.incrementAndGet();
        if (failBucketCheck) {
            throw new ArtifactStorageException(
                "TOS HeadBucket failed: status=403, code=AccessDenied, requestId=fake-request",
                null);
        }
        if (bucketsInOtherRegion.contains(bucket)) {
            return BucketCheckResult.REGION_MISMATCH;
        }
        return buckets.contains(bucket) ? BucketCheckResult.OK : BucketCheckResult.NOT_FOUND;
    }

    @Override
    public StoredObject putObject(
        String bucket, String key, InputStream content, long contentLength) {
        recordCall("putObject");
        putCalls.incrementAndGet();
        awaitPutGate();
        if (failPut) {
            throw new ArtifactStorageException(
                "TOS PutObject failed: status=500, code=InternalError, requestId=fake-request",
                null);
        }
        byte[] bytes;
        try {
            bytes = content.readNBytes(Math.toIntExact(contentLength));
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
        String versionId =
            versionedBuckets.contains(bucket) ? "v" + versionCounter.incrementAndGet() : "";
        StoredBlob blob = new StoredBlob(bytes, "\"" + md5Hex(bytes) + "\"", versionId);
        currentObjects.put(objectId(bucket, key), blob);
        if (!versionId.isEmpty()) {
            objectVersions.put(versionedObjectId(bucket, key, versionId), blob);
        }
        return new StoredObject(blob.etag(), versionId);
    }

    @Override
    public Optional<ObjectMetadata> headObject(String bucket, String key, String versionId) {
        recordCall("headObject");
        headObjectCalls.incrementAndGet();
        if (failHeadObject) {
            throw new ArtifactStorageException(
                "TOS HeadObject failed: status=503, code=ServiceUnavailable,"
                    + " requestId=fake-request",
                null);
        }
        StoredBlob blob =
            versionId == null || versionId.isEmpty()
                ? currentObjects.get(objectId(bucket, key))
                : objectVersions.get(versionedObjectId(bucket, key, versionId));
        return Optional.ofNullable(blob)
            .map(
                found ->
                    new ObjectMetadata(found.content().length, found.etag(), found.versionId()));
    }

    @Override
    public PresignedDownload presignGet(
        String bucket, String key, String versionId, String ifMatchEtag, Duration ttl) {
        recordCall("presignGet");
        presignCalls.incrementAndGet();
        StringBuilder url =
            new StringBuilder("https://")
                .append(bucket)
                .append(".fake-tos.test/")
                .append(key)
                .append("?X-Tos-Expires=")
                .append(ttl.toSeconds());
        Map<String, String> headers = new LinkedHashMap<>();
        if (versionId != null && !versionId.isEmpty()) {
            url.append("&versionId=").append(versionId);
        } else if (ifMatchEtag != null && !ifMatchEtag.isEmpty()) {
            headers.put("If-Match", ifMatchEtag);
        }
        url.append("&X-Tos-Signature=fake-signature");
        return new PresignedDownload(url.toString(), headers);
    }

    // ---- 测试用的开关和观察口 ----

    public void addBucket(String bucket) {
        buckets.add(bucket);
    }

    public void addBucketInOtherRegion(String bucket) {
        bucketsInOtherRegion.add(bucket);
    }

    /** 让这个 Bucket 像开启了版本控制一样：每次写入得到一个新的 VersionId，旧版本保留。 */
    public void enableVersioning(String bucket) {
        versionedBuckets.add(bucket);
    }

    public void failBucketCheck() {
        failBucketCheck = true;
    }

    public void failPut() {
        failPut = true;
    }

    public void failHeadObject() {
        failHeadObject = true;
    }

    /** 之后的写入会停在开头，直到调用 {@link #releasePuts()}。 */
    public void blockPuts(int expectedPuts) {
        putStarted = new CountDownLatch(expectedPuts);
        putGate = new CountDownLatch(1);
    }

    /** 等到 {@link #blockPuts} 里指定数量的写入都已经开始。 */
    public boolean awaitBlockedPuts(Duration timeout) throws InterruptedException {
        return putStarted.await(timeout.toMillis(), TimeUnit.MILLISECONDS);
    }

    public void releasePuts() {
        CountDownLatch gate = putGate;
        if (gate != null) {
            gate.countDown();
        }
        putGate = null;
        putStarted = null;
    }

    /** Bucket 里当前的对象；不存在时返回 null。 */
    public StoredBlob object(String bucket, String key) {
        return currentObjects.get(objectId(bucket, key));
    }

    public int objectCount() {
        return currentObjects.size();
    }

    /** 模拟对象被外部删除。 */
    public void removeObject(String bucket, String key) {
        currentObjects.remove(objectId(bucket, key));
    }

    /** 模拟对象被外部替换：绕过制品库服务直接改了内容。 */
    public void replaceObject(String bucket, String key, byte[] content) {
        currentObjects.put(
            objectId(bucket, key), new StoredBlob(content, "\"" + md5Hex(content) + "\"", ""));
    }

    public int checkBucketCalls() {
        return checkBucketCalls.get();
    }

    public int putCalls() {
        return putCalls.get();
    }

    public int headObjectCalls() {
        return headObjectCalls.get();
    }

    public int presignCalls() {
        return presignCalls.get();
    }

    /** 调用时线程上有事务或绑定连接的那些操作；应该一直是空的。 */
    public List<String> callsInsideTransaction() {
        return List.copyOf(callsInsideTransaction);
    }

    private void recordCall(String operation) {
        if (TransactionSynchronizationManager.isActualTransactionActive()
            || TransactionSynchronizationManager.isSynchronizationActive()
            || !TransactionSynchronizationManager.getResourceMap().isEmpty()) {
            callsInsideTransaction.add(operation);
        }
    }

    private void awaitPutGate() {
        CountDownLatch started = putStarted;
        CountDownLatch gate = putGate;
        if (gate == null) {
            return;
        }
        if (started != null) {
            started.countDown();
        }
        try {
            if (!gate.await(30, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Blocked put was never released");
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while a put was blocked", exception);
        }
    }

    private static String objectId(String bucket, String key) {
        return bucket + "/" + key;
    }

    private static String versionedObjectId(String bucket, String key, String versionId) {
        return bucket + "/" + key + "#" + versionId;
    }

    private static String md5Hex(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(content));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("MD5 is not available", exception);
        }
    }
}
