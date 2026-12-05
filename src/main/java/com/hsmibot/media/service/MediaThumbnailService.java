package com.hsmibot.media.service;

import com.hsmibot.common.api.ApiException;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Iterator;
import java.util.Locale;
import java.util.UUID;

/**
 * Generates small JPEG thumbnails for AVAILABLE image media.
 *
 * <p>Robot captures are stored as full-resolution originals (up to 25 MB). Rendering those originals
 * inside the capture gallery is slow, so the gallery requests this endpoint instead. The thumbnail is
 * generated once, cached on the local filesystem and served with an ETag so browsers can revalidate.</p>
 *
 * <p>Authorization is delegated to {@link MediaUploadService#download(Long, Long)}, which applies the
 * same House/MEDIA policy and AVAILABLE checks as the full content endpoint.</p>
 */
@Service
public class MediaThumbnailService {
    private static final String JPEG = "jpg";
    private static final int MAX_EDGE_DEFAULT = 640;
    private static final int GENERATION_STRIPES = 64;

    private final MediaUploadService uploads;
    private final Path cacheDir;
    private final int maxEdge;
    private final Object[] generationLocks = initLocks();

    private static Object[] initLocks() {
        Object[] locks = new Object[GENERATION_STRIPES];
        for (int i = 0; i < GENERATION_STRIPES; i++) locks[i] = new Object();
        return locks;
    }

    public MediaThumbnailService(MediaUploadService uploads,
                                 @Value("${app.media.thumbnail.dir:./var/media-thumbs}") String dir,
                                 @Value("${app.media.thumbnail.max-edge:640}") int maxEdge) {
        this.uploads = uploads;
        this.cacheDir = Path.of(dir).toAbsolutePath().normalize();
        this.maxEdge = maxEdge < 160 ? MAX_EDGE_DEFAULT : maxEdge;
    }

    @PostConstruct
    void initialize() throws IOException {
        Files.createDirectories(cacheDir);
    }

    /** Returns the cached/generated thumbnail for an image media the account is allowed to read. */
    public Thumbnail get(Long accountId, Long mediaId) {
        MediaUploadService.ReadableMeta meta = uploads.inspectReadable(accountId, mediaId);
        if (meta != null) {
            ThumbnailSpec spec = resolveSpec(mediaId, meta.contentType(), meta.size());
            if (Files.isRegularFile(spec.target())) {
                return new Thumbnail(spec.target(), spec.etag());
            }
            synchronized (generationLocks[Math.floorMod(mediaId, GENERATION_STRIPES)]) {
                if (Files.isRegularFile(spec.target())) {
                    return new Thumbnail(spec.target(), spec.etag());
                }
                return generateFromDownload(accountId, mediaId);
            }
        }
        return generateFromDownload(accountId, mediaId);
    }

    private Thumbnail generateFromDownload(Long accountId, Long mediaId) {
        MediaUploadService.Download original = uploads.download(accountId, mediaId);
        if (original == null || original.stream() == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "MEDIA_MISSING", "Không tìm thấy file media.");
        }
        ThumbnailSpec spec;
        try {
            spec = resolveSpec(mediaId, original.contentType(), original.size());
        } catch (ApiException unsupported) {
            closeQuietly(original.stream());
            throw unsupported;
        }
        if (!Files.isRegularFile(spec.target())) {
            try (InputStream in = original.stream()) {
                writeAtomically(in, spec.target());
            } catch (IOException e) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "THUMBNAIL_FAILED", "Không thể tạo thumbnail cho media này.");
            }
        } else {
            closeQuietly(original.stream());
        }
        return new Thumbnail(spec.target(), spec.etag());
    }

    private ThumbnailSpec resolveSpec(Long mediaId, String rawContentType, Long rawSize) {
        String contentType = rawContentType == null ? "" : rawContentType.toLowerCase(Locale.ROOT);
        if (!contentType.startsWith("image/")) {
            throw new ApiException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "THUMBNAIL_UNSUPPORTED", "Chỉ tạo thumbnail cho media ảnh.");
        }
        long size = rawSize == null || rawSize < 0 ? 0 : rawSize;
        String etag = "\"thumb-" + mediaId + "-" + size + "-" + maxEdge + "\"";
        Path target = cacheDir.resolve(mediaId + "-" + size + "-" + maxEdge + ".jpg");
        return new ThumbnailSpec(target, etag);
    }

    private record ThumbnailSpec(Path target, String etag) {}

    private void writeAtomically(InputStream in, Path target) throws IOException {
        Path temp = cacheDir.resolve(target.getFileName() + ".tmp-" + UUID.randomUUID());
        try {
            generate(in, temp);
            try {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private void generate(InputStream in, Path out) throws IOException {
        try (ImageInputStream imageInput = ImageIO.createImageInputStream(in)) {
            if (imageInput == null) throw new IOException("Unreadable image stream");
            Iterator<ImageReader> readers = ImageIO.getImageReaders(imageInput);
            if (!readers.hasNext()) throw new IOException("Unsupported image format");
            ImageReader reader = readers.next();
            try {
                reader.setInput(imageInput, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                int shortEdge = Math.max(1, Math.min(width, height));
                int subsampling = Math.max(1, shortEdge / maxEdge);
                javax.imageio.ImageReadParam readParam = reader.getDefaultReadParam();
                if (subsampling > 1) readParam.setSourceSubsampling(subsampling, subsampling, 0, 0);
                BufferedImage decoded = reader.read(0, readParam);
                BufferedImage scaled = scaleToRgb(decoded);
                if (!ImageIO.write(scaled, JPEG, out.toFile())) throw new IOException("No JPEG writer");
            } finally {
                reader.dispose();
            }
        }
    }

    private BufferedImage scaleToRgb(BufferedImage source) {
        int width = source.getWidth();
        int height = source.getHeight();
        int longEdge = Math.max(width, height);
        int targetWidth = width;
        int targetHeight = height;
        if (longEdge > maxEdge) {
            double ratio = (double) maxEdge / longEdge;
            targetWidth = Math.max(1, (int) Math.round(width * ratio));
            targetHeight = Math.max(1, (int) Math.round(height * ratio));
        }
        BufferedImage out = new BufferedImage(targetWidth, targetHeight, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = out.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            graphics.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            graphics.drawImage(source, 0, 0, targetWidth, targetHeight, null);
        } finally {
            graphics.dispose();
        }
        return out;
    }

    private static void closeQuietly(InputStream in) {
        try {
            in.close();
        } catch (IOException ignored) {
            // ignore
        }
    }

    public record Thumbnail(Path path, String etag) {}
}
