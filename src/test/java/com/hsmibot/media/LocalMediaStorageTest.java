package com.hsmibot.media;

import com.hsmibot.media.service.LocalMediaStorage;
import com.hsmibot.media.service.MediaStorage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

class LocalMediaStorageTest {
    @TempDir Path temp;
    LocalMediaStorage storage;
    @BeforeEach void init() { storage = storage(8, 32, 0, 3); }
    private LocalMediaStorage storage(long maxFile, long quota, long reserve, int concurrent) {
        return new LocalMediaStorage(temp.resolve("root").toString(), "", maxFile, quota, reserve, false, concurrent, "LOCAL_VPS");
    }

    @Test void streamsAndHashesActualBytesIncludingEmptyFile() throws Exception {
        byte[] bytes = "12345678".getBytes();
        MediaStorage.StoredObject stored = storage.store("house-1/a.bin", "application/octet-stream", new ByteArrayInputStream(bytes), bytes.length);
        assertEquals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)), stored.sha256());
        assertEquals(bytes.length, Files.size(temp.resolve("root/objects/house-1/a.bin")));
        assertEquals(0, storage.store("empty", "x", new ByteArrayInputStream(new byte[0]), 0).size());
        assertTrue(Files.exists(temp.resolve("root/objects/empty")));
    }

    @Test void stagingPublishInspectionAndCleanupAreIndependent() throws Exception {
        String token = java.util.UUID.randomUUID().toString();
        byte[] bytes = new byte[]{1, 2, 3};
        var staged = storage.stage(token, new ByteArrayInputStream(bytes), bytes.length);
        Path stagedPath = temp.resolve("root/.staging/" + token + ".part");
        Path target = temp.resolve("root/objects/a");
        assertTrue(Files.exists(stagedPath)); assertFalse(Files.exists(target));
        assertEquals(staged, storage.inspectStaging(token));
        assertEquals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)), staged.sha256());
        var result = storage.publish("a", "x", staged);
        assertTrue(Files.exists(stagedPath)); assertArrayEquals(bytes, Files.readAllBytes(target));
        assertEquals(result, storage.inspect("a", "x"));
        assertEquals(result, storage.publish("a", "x", staged));
        storage.cleanup(token);
        assertFalse(Files.exists(stagedPath)); assertArrayEquals(bytes, Files.readAllBytes(target));
        storage.cleanup(token);
    }

    @Test void stagedConflictAndInvalidTokenNeverOverwriteOrEscape() throws Exception {
        String first = java.util.UUID.randomUUID().toString(), second = java.util.UUID.randomUUID().toString();
        var a = storage.stage(first, new ByteArrayInputStream(new byte[]{1}), 1);
        var b = storage.stage(second, new ByteArrayInputStream(new byte[]{2}), 1);
        storage.publish("object", "x", a);
        assertThrows(FileAlreadyExistsException.class, () -> storage.publish("object", "x", b));
        assertThrows(IOException.class, () -> storage.stage("../escape", new ByteArrayInputStream(new byte[]{1}), 1));
        assertThrows(IOException.class, () -> storage.publish("../escape", "x", a));
        assertArrayEquals(new byte[]{1}, storage.open("object").readAllBytes());
        assertTrue(Files.exists(temp.resolve("root/.staging/" + second + ".part")));
    }

    @Test void changedStagingIsNotPublishedAndRemainsForInspection() throws Exception {
        String token = java.util.UUID.randomUUID().toString();
        var staged = storage.stage(token, new ByteArrayInputStream(new byte[]{1}), 1);
        Path path = temp.resolve("root/.staging/" + token + ".part");
        Files.write(path, new byte[]{2});
        assertThrows(IOException.class, () -> storage.publish("object", "x", staged));
        assertFalse(Files.exists(temp.resolve("root/objects/object")));
        assertArrayEquals(new byte[]{2}, Files.readAllBytes(path));
        storage.cleanup(token);
        assertFalse(Files.exists(path));
    }

    @Test void failedStageIsRetainedUntilExplicitCleanup() throws Exception {
        String token = java.util.UUID.randomUUID().toString();
        assertThrows(IOException.class, () -> storage.stage(token, new InputStreamFailure(), 4));
        Path path = temp.resolve("root/.staging/" + token + ".part");
        assertTrue(Files.exists(path));
        storage.cleanup(token);
        assertFalse(Files.exists(path));
    }

    @Test void acceptsExactMaximumAndSameContentRetryButRejectsDifferentContent() throws Exception {
        storage.store("max", "x", new ByteArrayInputStream(new byte[8]), 8);
        assertEquals(8, storage.store("max", "x", new ByteArrayInputStream(new byte[8]), 8).size());
        assertThrows(FileAlreadyExistsException.class, () -> storage.store("max", "x", new ByteArrayInputStream(new byte[]{1}), 1));
        assertThrows(IOException.class, () -> storage.store("too-big", "x", new ByteArrayInputStream(new byte[9]), 9));
        assertFalse(Files.exists(temp.resolve("root/objects/too-big")));
        assertStagingEmpty();
    }

    @Test void enforcesQuotaAndCleansStagingAfterInputFailure() throws Exception {
        var limited = storage(8, 8, 0, 3);
        limited.store("one", "x", new ByteArrayInputStream(new byte[8]), 8);
        assertThrows(IOException.class, () -> limited.store("two", "x", new ByteArrayInputStream(new byte[]{1}), 1));
        InputStreamFailure failure = new InputStreamFailure();
        assertThrows(IOException.class, () -> storage.store("broken", "x", failure, 4));
        assertFalse(Files.exists(temp.resolve("root/objects/broken")));
        assertStagingEmpty();
    }

    @Test void rejectsUploadWhenFreeSpaceReserveCannotBeMaintained() throws Exception {
        var limited = storage(8, 32, Long.MAX_VALUE, 3);
        assertThrows(IOException.class, () -> limited.store("denied", "x", new ByteArrayInputStream(new byte[]{1}), 1));
        assertFalse(Files.exists(temp.resolve("root/objects/denied")));
        assertStagingEmpty();
    }

    @Test void applicationStartupRequiresExclusiveStorageLock() throws Exception {
        var first = storage(8, 32, 0, 3); var second = storage(8, 32, 0, 3);
        var initialize = LocalMediaStorage.class.getDeclaredMethod("initialize"); initialize.setAccessible(true);
        var release = LocalMediaStorage.class.getDeclaredMethod("releaseInstanceLock"); release.setAccessible(true);
        try {
            initialize.invoke(first);
            var error = assertThrows(java.lang.reflect.InvocationTargetException.class, () -> initialize.invoke(second));
            assertInstanceOf(IllegalStateException.class, error.getCause());
            release.invoke(first);
            initialize.invoke(second);
        } finally { release.invoke(first); release.invoke(second); }
    }

    @Test void startupPreservesAndChargesExistingStaging() throws Exception {
        Path root = temp.resolve("root");
        Files.createDirectories(root.resolve(".staging"));
        Path orphan = root.resolve(".staging/retained.part");
        Files.write(orphan, new byte[8]);
        var limited = storage(8, 8, 0, 3);
        var initialize = LocalMediaStorage.class.getDeclaredMethod("initialize"); initialize.setAccessible(true);
        var release = LocalMediaStorage.class.getDeclaredMethod("releaseInstanceLock"); release.setAccessible(true);
        try {
            initialize.invoke(limited);
            assertThrows(IOException.class, () -> limited.store("new", "x", new ByteArrayInputStream(new byte[]{1}), 1));
            assertEquals(8, Files.size(orphan));
            assertFalse(Files.exists(root.resolve("objects/new")));
        } finally { release.invoke(limited); }
    }

    @Test void rejectsTraversalAndInvalidKeys() throws Exception {
        for (String key : new String[]{"../escape", "%2e%2e/escape", "a/../../escape", "/absolute", "a\\..\\b", "a//b", ""})
            assertThrows(IOException.class, () -> storage.exists(key), key);
        assertThrows(IOException.class, () -> storage.store("../escape", "x", new ByteArrayInputStream(new byte[0]), 0));
        assertFalse(Files.exists(temp.resolve("escape")));
    }

    @Test void rejectsNestedSymlinkWhenSupported() throws Exception {
        storage.store("safe/file", "x", new ByteArrayInputStream(new byte[]{1}), 1);
        Path outside = temp.resolve("outside"); Files.createDirectories(outside);
        Path nested = temp.resolve("root/objects/safe"); Files.delete(nested.resolve("file")); Files.delete(nested);
        try { Files.createSymbolicLink(nested, outside); }
        catch (UnsupportedOperationException | IOException | SecurityException unavailable) { return; }
        assertThrows(IOException.class, () -> storage.store("safe/evil", "x", new ByteArrayInputStream(new byte[]{1}), 1));
        assertFalse(Files.exists(outside.resolve("evil")));
    }

    @Test void rejectsSymlinkedStorageRootObjectsStagingAndDestination() throws Exception {
        Path outside=temp.resolve("outside-root");Files.createDirectories(outside);
        Path rootLink=temp.resolve("root-link");
        try { Files.createSymbolicLink(rootLink,outside); } catch(UnsupportedOperationException|IOException|SecurityException e){return;}
        var rootStorage=new LocalMediaStorage(rootLink.toString(),"",8,32,0,false,3,"LOCAL_VPS");
        assertThrows(IOException.class,()->rootStorage.store("x","x",new ByteArrayInputStream(new byte[]{1}),1));

        Path storageRoot=temp.resolve("safe-root");Files.createDirectories(storageRoot.resolve("objects"));
        Path outsideStage=temp.resolve("outside-stage");Files.createDirectories(outsideStage);
        Files.createSymbolicLink(storageRoot.resolve(".staging"),outsideStage);
        var stageStorage=new LocalMediaStorage(storageRoot.toString(),"",8,32,0,false,3,"LOCAL_VPS");
        assertThrows(IOException.class,()->stageStorage.store("x","x",new ByteArrayInputStream(new byte[]{1}),1));
        assertFalse(Files.exists(outsideStage.resolve("x")));

        Path objectRoot=temp.resolve("object-root");Files.createDirectories(objectRoot);
        Path outsideObjects=temp.resolve("outside-objects");Files.createDirectories(outsideObjects);
        Files.createSymbolicLink(objectRoot.resolve("objects"),outsideObjects);
        var objectStorage=new LocalMediaStorage(objectRoot.toString(),"",8,32,0,false,3,"LOCAL_VPS");
        assertThrows(IOException.class,()->objectStorage.store("x","x",new ByteArrayInputStream(new byte[]{1}),1));
        assertFalse(Files.exists(outsideObjects.resolve("x")));

        storage.store("destination","x",new ByteArrayInputStream(new byte[]{1}),1);
        Path destination=temp.resolve("root/objects/linked");
        Files.createSymbolicLink(destination,outside.resolve("target"));
        assertThrows(IOException.class,()->storage.store("linked","x",new ByteArrayInputStream(new byte[]{1}),1));
        assertFalse(Files.exists(outside.resolve("target")));
    }

    @Test void concurrentReservationsCannotExceedQuota() throws Exception {
        var limited = storage(8, 8, 0, 3);
        CountDownLatch entered = new CountDownLatch(2), release = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Callable<Boolean> writeA = () -> putWhileWaiting(limited, "a", entered, release);
            Callable<Boolean> writeB = () -> putWhileWaiting(limited, "b", entered, release);
            Future<Boolean> a = pool.submit(writeA), b = pool.submit(writeB);
            entered.await(2, TimeUnit.SECONDS); release.countDown();
            int success = (a.get(5, TimeUnit.SECONDS) ? 1 : 0) + (b.get(5, TimeUnit.SECONDS) ? 1 : 0);
            assertEquals(1, success);
            try (var files = Files.list(temp.resolve("root/objects"))) { assertEquals(1, files.count()); }
            assertStagingEmpty();
        } finally { release.countDown(); pool.shutdownNow(); }
    }
    private boolean putWhileWaiting(LocalMediaStorage target, String key, CountDownLatch entered, CountDownLatch release) {
        try {
            target.store(key, "x", new java.io.FilterInputStream(new ByteArrayInputStream(new byte[8])) {
                @Override public int read(byte[] b, int off, int len) throws IOException { entered.countDown(); try { release.await(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IOException(e); } return super.read(b, off, len); }
                @Override public int read() throws IOException { return super.read(); }
            }, 8); return true;
        } catch (IOException e) { return false; }
    }
    private void assertStagingEmpty() throws IOException { try (var files = Files.list(temp.resolve("root/.staging"))) { assertEquals(0, files.count()); } }

    private static class InputStreamFailure extends java.io.InputStream {
        @Override public int read() throws IOException { throw new IOException("injected read failure"); }
        @Override public int read(byte[] b, int off, int len) throws IOException { throw new IOException("injected read failure"); }
    }
}
