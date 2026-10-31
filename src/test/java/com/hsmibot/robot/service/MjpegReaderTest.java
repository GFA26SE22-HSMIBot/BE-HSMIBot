package com.hsmibot.robot.service;

import org.junit.jupiter.api.Test;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import static org.assertj.core.api.Assertions.*;

class MjpegReaderTest {
    static byte[] part(String boundary, String type, byte[] body) {
        var out = new ByteArrayOutputStream();
        out.writeBytes(("--" + boundary + "\r\nContent-Type: " + type + "\r\nContent-Length: " + body.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
        out.writeBytes(body);
        out.writeBytes("\r\n".getBytes(StandardCharsets.US_ASCII));
        return out.toByteArray();
    }
    static MjpegReader reader(byte[] body, int max) { return new MjpegReader(new ByteArrayInputStream(body), "frame", max); }
    static byte[] concat(byte[]... parts) { var out = new ByteArrayOutputStream(); for (var p : parts) out.writeBytes(p); return out.toByteArray(); }

    @Test void boundaryIsReadOnlyFromMjpegContentType() {
        assertThat(MjpegReader.boundary("multipart/x-mixed-replace; boundary=frame")).isEqualTo("frame");
        assertThat(MjpegReader.boundary("multipart/x-mixed-replace;boundary=\"--abc\"")).isEqualTo("abc");
        assertThat(MjpegReader.boundary("text/html")).isNull();
        assertThat(MjpegReader.boundary("multipart/x-mixed-replace")).isNull();
        assertThat(MjpegReader.boundary(null)).isNull();
    }

    @Test void readsConsecutiveJpegFramesThenCleanEnd() throws IOException {
        var r = reader(concat(part("frame", "image/jpeg", new byte[]{1, 2, 3}), part("frame", "image/jpeg", new byte[]{4})), 10);
        assertThat(r.next()).containsExactly(1, 2, 3);
        assertThat(r.next()).containsExactly(4);
        assertThat(r.next()).isNull();
    }

    @Test void closingDelimiterEndsTheStream() throws IOException {
        var r = reader(concat(part("frame", "image/jpeg", new byte[]{9}), "--frame--\r\n".getBytes()), 10);
        assertThat(r.next()).containsExactly(9);
        assertThat(r.next()).isNull();
    }

    @Test void rejectsFramesAboveTheLimitWithoutReadingThem() {
        assertThatThrownBy(() -> reader(part("frame", "image/jpeg", new byte[11]), 10).next()).isInstanceOf(IOException.class).hasMessageContaining("limit");
    }

    @Test void rejectsNonJpegPartsWrongBoundaryAndMissingLength() {
        assertThatThrownBy(() -> reader(part("frame", "text/html", new byte[]{1}), 10).next()).hasMessageContaining("image/jpeg");
        assertThatThrownBy(() -> reader(part("other", "image/jpeg", new byte[]{1}), 10).next()).hasMessageContaining("boundary");
        assertThatThrownBy(() -> reader("--frame\r\nContent-Type: image/jpeg\r\n\r\nxx".getBytes(), 10).next()).hasMessageContaining("length");
    }

    @Test void rejectsTruncatedFramesAndOversizedHeaderLines() {
        var full = part("frame", "image/jpeg", new byte[]{1, 2, 3, 4});
        var truncated = java.util.Arrays.copyOf(full, full.length - 4);
        assertThatThrownBy(() -> reader(truncated, 10).next()).isInstanceOf(IOException.class);
        var longLine = ("--frame\r\nX-Pad: " + "a".repeat(2000) + "\r\n").getBytes();
        assertThatThrownBy(() -> reader(longLine, 10).next()).hasMessageContaining("too long");
    }
}
