package com.hsmibot.robot.service;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Reads JPEG parts from a multipart/x-mixed-replace body with bounded memory: every part must carry
 * Content-Type image/jpeg and a Content-Length no larger than maxFrameBytes (the robot always sends both).
 */
final class MjpegReader {
    private static final int MAX_LINE = 1024;
    private static final int MAX_HEADERS = 16;
    private final InputStream in;
    private final String delimiter;
    private final int maxFrameBytes;

    MjpegReader(InputStream in, String boundary, int maxFrameBytes) {
        this.in = in;
        this.delimiter = "--" + boundary;
        this.maxFrameBytes = maxFrameBytes;
    }

    /** Boundary from a Content-Type header, or null if it is not an MJPEG multipart stream. */
    static String boundary(String contentType) {
        if (contentType == null || !contentType.toLowerCase(Locale.ROOT).startsWith("multipart/x-mixed-replace")) return null;
        for (String param : contentType.split(";")) {
            var kv = param.trim().split("=", 2);
            if (kv.length == 2 && kv[0].trim().equalsIgnoreCase("boundary")) {
                String value = kv[1].trim().replace("\"", "");
                if (value.startsWith("--")) value = value.substring(2);
                return value.isEmpty() || value.length() > 70 ? null : value;
            }
        }
        return null;
    }

    /** Next JPEG frame, or null at a clean end of stream. */
    byte[] next() throws IOException {
        String line;
        do {
            line = line();
            if (line == null) return null;
        } while (line.isEmpty());
        if (line.equals(delimiter + "--")) return null;
        if (!line.equals(delimiter)) throw new IOException("MJPEG part does not start with the boundary");
        String type = null;
        int length = -1;
        for (int i = 0; ; i++) {
            line = line();
            if (line == null) throw new EOFException("MJPEG stream ended inside part headers");
            if (line.isEmpty()) break;
            if (i >= MAX_HEADERS) throw new IOException("Too many MJPEG part headers");
            int colon = line.indexOf(':');
            if (colon < 0) continue;
            String name = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
            String value = line.substring(colon + 1).trim();
            if (name.equals("content-type")) type = value.toLowerCase(Locale.ROOT);
            if (name.equals("content-length")) {
                try { length = Integer.parseInt(value); } catch (NumberFormatException e) { throw new IOException("Invalid MJPEG Content-Length"); }
            }
        }
        if (type == null || !type.startsWith("image/jpeg")) throw new IOException("MJPEG part is not image/jpeg");
        if (length <= 0 || length > maxFrameBytes) throw new IOException("MJPEG frame length missing or above limit");
        byte[] frame = in.readNBytes(length);
        if (frame.length != length) throw new EOFException("MJPEG stream ended inside a frame");
        return frame;
    }

    private String line() throws IOException {
        var buffer = new byte[MAX_LINE];
        int size = 0;
        while (true) {
            int b = in.read();
            if (b < 0) {
                if (size == 0) return null;
                throw new EOFException("MJPEG stream ended inside a line");
            }
            if (b == '\n') break;
            if (size == MAX_LINE) throw new IOException("MJPEG header line too long");
            buffer[size++] = (byte) b;
        }
        if (size > 0 && buffer[size - 1] == '\r') size--;
        return new String(buffer, 0, size, StandardCharsets.ISO_8859_1);
    }
}
