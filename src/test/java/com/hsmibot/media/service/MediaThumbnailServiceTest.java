package com.hsmibot.media.service;

import com.hsmibot.common.api.ApiException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpStatus;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Thumbnail generation/caching without touching the real media storage or database. */
class MediaThumbnailServiceTest {
    private static final long ACCOUNT = 1L;
    private static final long MEDIA = 7L;

    @TempDir
    Path dir;

    private MediaUploadService uploads;
    private MediaThumbnailService service;

    @BeforeEach
    void setUp() throws Exception {
        uploads = mock(MediaUploadService.class);
        service = new MediaThumbnailService(uploads, dir.resolve("thumbs").toString(), 640);
        service.initialize();
    }

    @Test
    void generatesCachedJpegResizedToMaxEdge() throws Exception {
        byte[] original = jpeg(1280, 960);
        when(uploads.download(ACCOUNT, MEDIA)).thenAnswer(invocation -> download(original, "image/jpeg"));

        MediaThumbnailService.Thumbnail first = service.get(ACCOUNT, MEDIA);

        assertTrue(Files.isRegularFile(first.path()));
        assertEquals("\"thumb-" + MEDIA + "-" + original.length + "-640\"", first.etag());
        BufferedImage decoded = ImageIO.read(first.path().toFile());
        assertEquals(640, Math.max(decoded.getWidth(), decoded.getHeight()));
        assertEquals(480, Math.min(decoded.getWidth(), decoded.getHeight()));

        MediaThumbnailService.Thumbnail second = service.get(ACCOUNT, MEDIA);
        assertEquals(first.path(), second.path());
        assertEquals(first.etag(), second.etag());
        verify(uploads, times(2)).download(ACCOUNT, MEDIA);
        try (var files = Files.list(first.path().getParent())) {
            assertEquals(1, files.count());
        }
    }

    @Test
    void keepsSmallImagesWithoutUpscaling() throws Exception {
        byte[] original = jpeg(320, 200);
        when(uploads.download(ACCOUNT, MEDIA)).thenAnswer(invocation -> download(original, "image/png"));

        MediaThumbnailService.Thumbnail thumb = service.get(ACCOUNT, MEDIA);

        BufferedImage decoded = ImageIO.read(thumb.path().toFile());
        assertEquals(320, decoded.getWidth());
        assertEquals(200, decoded.getHeight());
    }

    @Test
    void rejectsNonImageMedia() {
        byte[] video = new byte[] {0, 0, 0, 24};
        when(uploads.download(ACCOUNT, MEDIA)).thenAnswer(invocation -> download(video, "video/mp4"));

        ApiException error = assertThrows(ApiException.class, () -> service.get(ACCOUNT, MEDIA));

        assertEquals(HttpStatus.UNSUPPORTED_MEDIA_TYPE, error.status());
        assertEquals("THUMBNAIL_UNSUPPORTED", error.code());
    }

    @Test
    void reportsMissingDownload() {
        when(uploads.download(eq(ACCOUNT), eq(MEDIA))).thenReturn(null);

        ApiException error = assertThrows(ApiException.class, () -> service.get(ACCOUNT, MEDIA));

        assertEquals(HttpStatus.NOT_FOUND, error.status());
        assertEquals("MEDIA_MISSING", error.code());
    }

    @Test
    void rejectsUndecodableImageStream() {
        byte[] broken = new byte[] {1, 2, 3, 4, 5};
        when(uploads.download(ACCOUNT, MEDIA)).thenAnswer(invocation -> download(broken, "image/jpeg"));

        ApiException error = assertThrows(ApiException.class, () -> service.get(ACCOUNT, MEDIA));

        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, error.status());
        assertEquals("THUMBNAIL_FAILED", error.code());
    }

    @Test
    void cacheIsStableAfterFirstGeneration() throws Exception {
        byte[] original = jpeg(800, 600);
        when(uploads.download(ACCOUNT, MEDIA)).thenAnswer(invocation -> download(original, "image/jpeg"));

        MediaThumbnailService.Thumbnail first = service.get(ACCOUNT, MEDIA);
        byte[] cached = Files.readAllBytes(first.path());
        MediaThumbnailService.Thumbnail second = service.get(ACCOUNT, MEDIA);

        assertArrayEquals(cached, Files.readAllBytes(second.path()));
        verify(uploads, times(2)).download(any(), any());
    }

    @Test
    void skipsDownloadStreamAndWriteLocksWhenInspectReadableMatchesDiskCache() throws Exception {
        byte[] original = jpeg(1280, 960);
        when(uploads.inspectReadable(ACCOUNT, MEDIA))
                .thenReturn(new MediaUploadService.ReadableMeta("image/jpeg", (long) original.length));
        when(uploads.download(ACCOUNT, MEDIA)).thenAnswer(invocation -> download(original, "image/jpeg"));

        MediaThumbnailService.Thumbnail first = service.get(ACCOUNT, MEDIA);
        assertTrue(Files.isRegularFile(first.path()));
        verify(uploads, times(1)).download(ACCOUNT, MEDIA);

        MediaThumbnailService.Thumbnail second = service.get(ACCOUNT, MEDIA);
        assertEquals(first.path(), second.path());
        assertEquals(first.etag(), second.etag());
        // Cache hit must NOT call uploads.download a second time
        verify(uploads, times(1)).download(ACCOUNT, MEDIA);
    }

    @Test
    void rejectsNonImageViaInspectReadableWithoutOpeningStorageStream() {
        when(uploads.inspectReadable(ACCOUNT, MEDIA))
                .thenReturn(new MediaUploadService.ReadableMeta("video/mp4", 4096L));

        ApiException error = assertThrows(ApiException.class, () -> service.get(ACCOUNT, MEDIA));

        assertEquals(HttpStatus.UNSUPPORTED_MEDIA_TYPE, error.status());
        assertEquals("THUMBNAIL_UNSUPPORTED", error.code());
        verify(uploads, never()).download(any(), any());
    }

    private static MediaUploadService.Download download(byte[] bytes, String contentType) {
        return new MediaUploadService.Download(new ByteArrayInputStream(bytes), contentType, (long) bytes.length);
    }

    private static byte[] jpeg(int width, int height) throws Exception {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        try {
            graphics.setPaint(new GradientPaint(0, 0, Color.RED, width, height, Color.BLUE));
            graphics.fillRect(0, 0, width, height);
        } finally {
            graphics.dispose();
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "jpg", out);
        return out.toByteArray();
    }
}
