package com.hsmibot.media;

import com.hsmibot.media.service.LocalMediaStorage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** A separate JVM is killed during an actual staging write; no production paths are used. */
class LocalMediaStorageProcessCrashTest {
    @Test void killedDuringStagingRestartPreservesIncompleteFile(@TempDir Path temp) throws Exception {
        Path root = temp.resolve("media"), ready = temp.resolve("writing"), log = temp.resolve("child.log");
        Process writer = child("write", root, ready, log);
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
            while (!Files.exists(ready) && writer.isAlive() && System.nanoTime() < deadline) Thread.sleep(25);
            assertTrue(Files.exists(ready), "writer did not reach staging: " + (Files.exists(log) ? Files.readString(log) : ""));
            try (var entries = Files.list(root.resolve(".staging"))) { assertEquals(1, entries.count()); }
            Process competing = child("restart", root, ready, log);
            assertTrue(competing.waitFor(20, TimeUnit.SECONDS));
            assertNotEquals(0, competing.exitValue(), "second backend must not acquire an active media root");
            assertTrue(writer.destroyForcibly().waitFor(10, TimeUnit.SECONDS));
            assertFalse(Files.exists(root.resolve("objects/object")));
            Process restart = child("restart", root, ready, log);
            assertTrue(restart.waitFor(20, TimeUnit.SECONDS));
            assertEquals(0, restart.exitValue(), Files.readString(log));
            try (var entries = Files.list(root.resolve(".staging"))) { assertEquals(1, entries.count()); }
            assertFalse(Files.exists(root.resolve("objects/object")));
        } finally { if (writer.isAlive()) writer.destroyForcibly().waitFor(10, TimeUnit.SECONDS); }
    }

    private Process child(String mode, Path root, Path marker, Path log) throws IOException {
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        return new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-cp", classpath,
                Worker.class.getName(), mode, root.toString(), marker.toString()).redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.appendTo(log.toFile())).start();
    }

    public static class Worker {
        public static void main(String[] args) throws Exception {
            Path root = Path.of(args[1]), marker = Path.of(args[2]);
            var storage = new LocalMediaStorage(root.toString(), "", 1024, 4096, 0, false, 1, "LOCAL_VPS");
            var init = LocalMediaStorage.class.getDeclaredMethod("initialize"); init.setAccessible(true); init.invoke(storage);
            if ("restart".equals(args[0])) return;
            storage.store("object", "application/octet-stream", new InputStream() {
                private boolean first = true;
                @Override public int read() throws IOException {
                    if (first) { first = false; return 1; }
                    Files.writeString(marker, "staging");
                    try { Thread.sleep(TimeUnit.MINUTES.toMillis(2)); }
                    catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IOException(e); }
                    return -1;
                }
            }, 2);
        }
    }
}
