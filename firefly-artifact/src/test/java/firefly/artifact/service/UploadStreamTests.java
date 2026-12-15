package firefly.artifact.service;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.concurrent.atomic.AtomicBoolean;

class UploadStreamTests {

    /** "abc" 的 SHA-256，来自 FIPS 180-2 的示例。 */
    private static final String SHA256_OF_ABC =
        "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";

    @Test
    void computesSha256AndCountsBytes() throws IOException {
        byte[] content = "abc".getBytes(StandardCharsets.US_ASCII);
        UploadStream stream = new UploadStream(new ByteArrayInputStream(content), content.length);

        assertArrayEquals(content, stream.readAllBytes());

        assertEquals(3, stream.count());
        assertTrue(stream.isComplete());
        assertFalse(stream.sourceFailed());
        assertEquals(SHA256_OF_ABC, stream.sha256Hex());
    }

    @Test
    void computesTheSameSha256WhateverTheReadSizes() throws Exception {
        byte[] content = new byte[70_000];
        for (int index = 0; index < content.length; index++) {
            content[index] = (byte) (index * 31 + 7);
        }
        String expected =
            HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));

        UploadStream stream = new UploadStream(new ByteArrayInputStream(content), content.length);
        // 混着用单字节读取和各种大小的缓冲区。
        byte[] buffer = new byte[4096];
        int size = 1;
        while (true) {
            int read = size == 1 ? stream.read() : stream.read(buffer, 0, size);
            if (read < 0) {
                break;
            }
            size = size >= buffer.length ? 1 : size * 3;
            size = Math.min(size, buffer.length);
        }

        assertEquals(content.length, stream.count());
        assertTrue(stream.isComplete());
        assertEquals(expected, stream.sha256Hex());
    }

    /** 请求体比 Content-Length 短：读取失败，并且记下是请求体出的问题。 */
    @Test
    void failsWhenTheBodyIsShorterThanDeclared() throws IOException {
        byte[] content = "only ten b".getBytes(StandardCharsets.US_ASCII);
        UploadStream stream = new UploadStream(new ByteArrayInputStream(content), 100);

        byte[] buffer = new byte[64];
        assertEquals(10, stream.read(buffer, 0, buffer.length));
        EOFException exception =
            assertThrows(EOFException.class, () -> stream.read(buffer, 0, buffer.length));

        assertTrue(exception.getMessage().contains("10 of 100"));
        assertTrue(stream.sourceFailed());
        assertFalse(stream.isComplete());
        assertEquals(10, stream.count());
    }

    /** 请求体比 Content-Length 长：只读声明的那么多，校验值也只算这一部分。 */
    @Test
    void neverReadsPastTheDeclaredLength() throws IOException {
        ByteArrayInputStream source =
            new ByteArrayInputStream("abcEXTRA".getBytes(StandardCharsets.US_ASCII));
        UploadStream stream = new UploadStream(source, 3);

        assertArrayEquals("abc".getBytes(StandardCharsets.US_ASCII), stream.readAllBytes());
        assertEquals(-1, stream.read());
        assertEquals(-1, stream.read(new byte[8], 0, 8));

        assertTrue(stream.isComplete());
        assertFalse(stream.sourceFailed());
        assertEquals(3, stream.count());
        assertEquals(SHA256_OF_ABC, stream.sha256Hex());
        // 多出来的字节还留在底下的流里。
        assertEquals(5, source.available());
    }

    @Test
    void remembersThatTheSourceFailed() {
        IOException failure = new IOException("connection reset");
        InputStream source =
            new InputStream() {
                @Override
                public int read() throws IOException {
                    throw failure;
                }

                @Override
                public int read(byte[] buffer, int offset, int length) throws IOException {
                    throw failure;
                }
            };
        UploadStream stream = new UploadStream(source, 10);

        assertSame(failure, assertThrows(IOException.class, () -> stream.read(new byte[4], 0, 4)));
        assertTrue(stream.sourceFailed());
        assertFalse(stream.isComplete());
    }

    @Test
    void aZeroLengthReadDoesNotTouchTheSource() throws IOException {
        UploadStream stream = new UploadStream(new ByteArrayInputStream(new byte[0]), 5);

        assertEquals(0, stream.read(new byte[4], 0, 0));
        assertFalse(stream.sourceFailed());
    }

    /** 每个字节只经过一次：不支持 mark/reset，存储的 SDK 因此不会重发请求体。 */
    @Test
    void doesNotSupportMark() {
        UploadStream stream = new UploadStream(new ByteArrayInputStream(new byte[1]), 1);

        assertFalse(stream.markSupported());
        assertThrows(IOException.class, stream::reset);
    }

    /** 请求体的流归 Servlet 容器管，存储的 SDK 关闭它拿到的流时不能连带关掉。 */
    @Test
    void closeLeavesTheSourceOpen() throws IOException {
        AtomicBoolean closed = new AtomicBoolean();
        InputStream source =
            new ByteArrayInputStream("abc".getBytes(StandardCharsets.US_ASCII)) {
                @Override
                public void close() {
                    closed.set(true);
                }
            };
        UploadStream stream = new UploadStream(source, 3);

        stream.close();

        assertFalse(closed.get());
        assertEquals('a', stream.read());
    }
}
