package com.hsmibot.c7;

import org.junit.jupiter.api.Test;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import static org.assertj.core.api.Assertions.*;
import static com.hsmibot.c7.C7Support.*;

class C8AttemptTest {
    private Path directory() throws Exception {
        return Files.createTempDirectory(Path.of("/private/tmp"),"hsmibot-c8-offline-",PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
    }
    private void remove(Path p) throws Exception {try(var files=Files.list(p)){for(var f:files.toList())Files.delete(f);}Files.delete(p);}
    @Test void retainsConsumedScopeHandoffAndCleanupAfterInterruptedBackend() throws Exception {
        Path p=directory();
        try {
            var a=C8Attempt.reserve(p);a.fixture(new Fixture(1,2,3));a.handoff(C8SessionTest.handoff());a.cleanup(false);
            assertThatThrownBy(()->C8Attempt.reserve(p)).hasMessage("C8_STATE_ALREADY_USED");
            assertThatThrownBy(()->a.handoff(C8SessionTest.handoff())).hasMessage("C8_HANDOFF_ALREADY_RECORDED");
            assertThat(readJson(privateFile(p.resolve("c8-cleanup.json"))).path("state").asText()).isEqualTo("CLEANUP_REQUIRED");
            a.cleanup(true);assertThat(readJson(privateFile(p.resolve("c8-cleanup.json"))).path("state").asText()).isEqualTo("BACKEND_FENCED");
            assertThat(readJson(privateFile(p.resolve("c8-scope.json"))).path("workflowId").asLong()).isEqualTo(3);
        }finally{remove(p);}
    }
    @Test void neverUsesC7DirectoryOrOverwritesExistingFiles() throws Exception {
        Path p=directory();
        try {
            Files.writeString(p.resolve("previous-evidence"),"unchanged");
            assertThatThrownBy(()->C8Attempt.reserve(p)).hasMessage("C8_STATE_ALREADY_USED");
            assertThat(Files.readString(p.resolve("previous-evidence"))).isEqualTo("unchanged");
        }finally{remove(p);}
        Path old=Files.createTempDirectory(Path.of("/private/tmp"),"hsmibot-c7-offline-");
        try {assertThatThrownBy(()->C8Attempt.reserve(old)).hasMessage("C8_FRESH_EXTERNAL_STATE_REQUIRED");}finally{Files.delete(old);}
    }
    @Test void twoSimultaneousReservationsHaveExactlyOneWinner() throws Exception {
        Path p=directory();var pool=java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var start=new java.util.concurrent.CountDownLatch(1);
            java.util.concurrent.Callable<Boolean> claim=()->{start.await();try{C8Attempt.reserve(p);return true;}catch(Exception e){return false;}};
            var one=pool.submit(claim);var two=pool.submit(claim);start.countDown();
            assertThat(java.util.List.of(one.get(5,java.util.concurrent.TimeUnit.SECONDS),two.get(5,java.util.concurrent.TimeUnit.SECONDS))).containsExactlyInAnyOrder(true,false);
        }finally{pool.shutdownNow();remove(p);}
    }
    @Test void rejectsPrivateStateInsideAnotherGitCheckout() throws Exception {
        Path p=directory();Path nested=p.resolve("hsmibot-c8-nested");
        try {
            Files.createFile(p.resolve(".git"));Files.createDirectory(nested);
            assertThatThrownBy(()->C8Attempt.reserve(nested)).hasMessage("C8_STATE_INSIDE_GIT");
        }finally{Files.deleteIfExists(nested);remove(p);}
    }
}
