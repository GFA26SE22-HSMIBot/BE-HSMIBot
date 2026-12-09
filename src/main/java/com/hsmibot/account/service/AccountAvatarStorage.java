package com.hsmibot.account.service;

import com.hsmibot.common.api.ApiException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Base64;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/** Safe local storage for user account avatars uploaded from Mobile or Web. */
@Component
public class AccountAvatarStorage {
    public static final long MAX_BYTES = 5_242_880L;
    public static final int MAX_DIMENSION = 512;
    public static final String AVATAR_PATH_PREFIX = "/api/accounts/avatars/";
    public static final String KEY_PATTERN = "^account-[1-9][0-9]{0,18}-[a-f0-9-]{36}\\.(jpg|png)$";

    private final Path root;

    public AccountAvatarStorage(@Value("${app.avatar.storage-root:./var/avatars}") String directory) {
        root = Path.of(directory).toAbsolutePath().normalize();
        var working = Path.of("").toAbsolutePath().normalize();
        var userDirectory = Path.of(System.getProperty("user.home")).toAbsolutePath().normalize();
        if (root.getParent() == null || working.startsWith(root) || userDirectory.startsWith(root) || root.getNameCount() < 2) {
            throw new IllegalArgumentException("Avatar storage must be a dedicated subdirectory.");
        }
    }

    public record Prepared(byte[] bytes, String contentType) {}

    public record AvatarResource(byte[] bytes, String contentType) {}

    public Prepared prepare(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_IMAGE", "Ảnh đại diện không được để trống.");
        }
        if (file.getSize() > MAX_BYTES) {
            throw new ApiException(HttpStatus.PAYLOAD_TOO_LARGE, "FILE_TOO_LARGE", "Ảnh đại diện tối đa 5 MB.");
        }
        try {
            byte[] source;
            try (var stream = file.getInputStream()) {
                source = stream.readNBytes((int) MAX_BYTES + 1);
            }
            return prepareBytes(source);
        } catch (ApiException ex) {
            throw ex;
        } catch (IOException | IllegalArgumentException ex) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_IMAGE", "Không thể đọc tệp ảnh hợp lệ.");
        }
    }

    public Prepared prepareBase64(String dataUrl) {
        if (dataUrl == null || dataUrl.isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_IMAGE", "Ảnh đại diện không được để trống.");
        }
        String trimmed = dataUrl.trim();
        int commaIdx = trimmed.indexOf(',');
        String base64Payload = (trimmed.startsWith("data:") && commaIdx > 0)
                ? trimmed.substring(commaIdx + 1)
                : trimmed;
        if (base64Payload.length() > (MAX_BYTES * 4L / 3L) + 128L) {
            throw new ApiException(HttpStatus.PAYLOAD_TOO_LARGE, "FILE_TOO_LARGE", "Ảnh đại diện tối đa 5 MB.");
        }
        final byte[] decoded;
        try {
            decoded = Base64.getDecoder().decode(base64Payload.replaceAll("\\s+", ""));
        } catch (IllegalArgumentException ex) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_IMAGE", "Dữ liệu ảnh Base64 không hợp lệ.");
        }
        return prepareBytes(decoded);
    }

    public Prepared prepareBytes(byte[] source) {
        if (source == null || source.length == 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_IMAGE", "Ảnh đại diện không được để trống.");
        }
        if (source.length > MAX_BYTES) {
            throw new ApiException(HttpStatus.PAYLOAD_TOO_LARGE, "FILE_TOO_LARGE", "Ảnh đại diện quá lớn.");
        }
        try (var input = ImageIO.createImageInputStream(new ByteArrayInputStream(source))) {
                var readers = ImageIO.getImageReaders(input);
                if (!readers.hasNext()) {
                    throw new ApiException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "UNSUPPORTED_IMAGE_TYPE", "Chỉ hỗ trợ ảnh JPG hoặc PNG.");
                }
                var reader = readers.next();
                try {
                    String format = reader.getFormatName().toLowerCase(Locale.ROOT);
                    if (!Set.of("jpeg", "jpg", "png").contains(format)) {
                        throw new ApiException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "UNSUPPORTED_IMAGE_TYPE", "Chỉ hỗ trợ ảnh JPG hoặc PNG.");
                    }
                    reader.setInput(input, true, true);
                    int srcW = reader.getWidth(0);
                    int srcH = reader.getHeight(0);
                    if (srcW <= 0 || srcH <= 0 || (long) srcW * srcH > 25_000_000L) {
                        throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_IMAGE", "Kích thước ảnh không hợp lệ.");
                    }
                    BufferedImage decoded = reader.read(0);
                    if (decoded == null) {
                        throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_IMAGE", "Không giải mã được tệp ảnh.");
                    }
                    int dstW = srcW;
                    int dstH = srcH;
                    if (Math.max(srcW, srcH) > MAX_DIMENSION) {
                        double scale = (double) MAX_DIMENSION / Math.max(srcW, srcH);
                        dstW = Math.max(1, (int) Math.round(srcW * scale));
                        dstH = Math.max(1, (int) Math.round(srcH * scale));
                    }
                    boolean isPng = "png".equals(format);
                    BufferedImage normalized = new BufferedImage(
                            dstW,
                            dstH,
                            isPng ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB
                    );
                    Graphics2D g = normalized.createGraphics();
                    try {
                        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
                        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                        g.drawImage(decoded, 0, 0, dstW, dstH, null);
                    } finally {
                        g.dispose();
                    }
                    ByteArrayOutputStream output = new ByteArrayOutputStream();
                    String encoding = isPng ? "png" : "jpeg";
                    if (!ImageIO.write(normalized, encoding, output)) {
                        throw new IOException("No image writer");
                    }
                    byte[] bytes = output.toByteArray();
                    if (bytes.length > MAX_BYTES) {
                        throw new ApiException(HttpStatus.PAYLOAD_TOO_LARGE, "FILE_TOO_LARGE", "Ảnh sau chuẩn hóa vẫn vượt quá 5 MB.");
                    }
                    return new Prepared(bytes, "image/" + encoding);
                } finally {
                    reader.dispose();
                }
        } catch (ApiException ex) {
            throw ex;
        } catch (IOException | IllegalArgumentException ex) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_IMAGE", "Không thể đọc tệp ảnh hợp lệ.");
        }
    }

    public String write(Prepared image, Long accountId) {
        if (accountId == null || accountId <= 0) {
            throw new IllegalArgumentException("Positive accountId required");
        }
        String ext = "image/png".equals(image.contentType()) ? ".png" : ".jpg";
        String key = "account-" + accountId + "-" + UUID.randomUUID() + ext;
        Path staging = null;
        try {
            initialize();
            staging = Files.createTempFile(root, "avatar-", ".tmp");
            try {
                Files.setPosixFilePermissions(staging, PosixFilePermissions.fromString("rw-r--r--"));
            } catch (UnsupportedOperationException ignored) {
                // Windows filesystem does not support POSIX permissions.
            }
            Files.write(staging, image.bytes());
            Files.move(staging, path(key), StandardCopyOption.ATOMIC_MOVE);
            return key;
        } catch (IOException ex) {
            if (staging != null) {
                try {
                    Files.deleteIfExists(staging);
                } catch (IOException ignored) {
                }
            }
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "AVATAR_STORAGE_UNAVAILABLE", "Chưa lưu được ảnh đại diện. Vui lòng thử lại.");
        }
    }

    public AvatarResource read(String key) {
        if (key == null || !key.matches(KEY_PATTERN)) {
            throw new ApiException(HttpStatus.NOT_FOUND, "AVATAR_NOT_FOUND", "Không tìm thấy ảnh đại diện.");
        }
        try {
            initialize();
            Path target = path(key);
            if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
                throw new ApiException(HttpStatus.NOT_FOUND, "AVATAR_NOT_FOUND", "Không tìm thấy ảnh đại diện.");
            }
            try (var in = Files.newInputStream(target, LinkOption.NOFOLLOW_LINKS)) {
                byte[] bytes = in.readNBytes((int) MAX_BYTES + 1);
                if (bytes.length > MAX_BYTES) {
                    throw new IOException("Avatar file exceeds limit");
                }
                String contentType = key.endsWith(".png") ? "image/png" : "image/jpeg";
                return new AvatarResource(bytes, contentType);
            }
        } catch (ApiException ex) {
            throw ex;
        } catch (IOException ex) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "AVATAR_STORAGE_UNAVAILABLE", "Chưa tải được ảnh đại diện.");
        }
    }

    public void deleteIfManaged(String avatarUrl) {
        if (avatarUrl == null || !avatarUrl.startsWith(AVATAR_PATH_PREFIX)) {
            return;
        }
        String key = avatarUrl.substring(AVATAR_PATH_PREFIX.length());
        if (!key.matches(KEY_PATTERN)) {
            return;
        }
        try {
            initialize();
            Files.deleteIfExists(path(key));
        } catch (IOException ignored) {
            // Cleanup of superseded avatar must not break the updated profile response.
        }
    }

    private void initialize() throws IOException {
        Files.createDirectories(root);
        if (Files.isSymbolicLink(root) || !root.toRealPath().equals(root)) {
            throw new IOException("Avatar storage symlinks are not allowed");
        }
    }

    private Path path(String key) throws IOException {
        if (key == null || !key.matches(KEY_PATTERN)) {
            throw new IOException("Invalid avatar storage key");
        }
        Path p = root.resolve(key).normalize();
        if (!p.getParent().equals(root) || Files.isSymbolicLink(p)) {
            throw new IOException("Unsafe avatar path");
        }
        return p;
    }
}
