package com.hsmibot.c7;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import static org.assertj.core.api.Assertions.*;
import static com.hsmibot.c7.C7Support.*;
import static com.hsmibot.c7.C8SessionTest.*;

/** Explicit test frames only; the production integration test captures through the real inbox/outbox. */
class C8PayloadExportsTest {
    @TempDir Path root;
    C8BoundedLauncherTest.Simulated fixture(String name) throws Exception {
        var dir=Files.createDirectory(root.resolve("hsmibot-c8-"+name),PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        var h=handoff();var exports=new C8PayloadExports(C8Attempt.reserve(dir));exports.bind(h);
        return new C8BoundedLauncherTest.Simulated(h,NOW,exports,root.resolve("robot-"+name));
    }
    @Test void threeRawBodiesArePrivateAndDuplicateFramesDoNotRewriteArtifacts() throws Exception {
        var io=fixture("raw");assertThat(io.exports.complete()).isFalse();io.exchange();assertThat(io.exports.complete()).isTrue();
        var before=Files.readAllBytes(io.exports.ack());var modified=Files.getLastModifiedTime(io.exports.ack());io.exchange();
        assertThat(Files.readAllBytes(io.exports.ack())).isEqualTo(before);assertThat(Files.getLastModifiedTime(io.exports.ack())).isEqualTo(modified);
        for(Path path:java.util.List.of(io.exports.command(),io.exports.result(),io.exports.ack())) {
            assertThat(Files.getPosixFilePermissions(path)).isEqualTo(PosixFilePermissions.fromString("rw-------"));
            assertThat(JSON.readTree(Files.readString(path)).has("data")).isFalse();
        }
    }
    @Test void missingOrChangedFilesCannotBeReconstructedFromExpectedResults() throws Exception {
        var io=fixture("missing");io.exports.commandPublished(io.h.path("command").toString());assertThat(io.exports.complete()).isFalse();
        io.exchange();Files.delete(io.exports.result());assertThatThrownBy(io.exports::complete).isInstanceOf(IllegalStateException.class);
        var changed=fixture("changed");changed.exchange();Files.writeString(changed.exports.ack(),"{}");
        assertThatThrownBy(changed.exports::complete).hasMessage("C8_EXPORT_CHANGED");
    }
    @Test void conflictingInboundResultsAndPreexistingArtifactsAreNeverOverwritten() throws Exception {
        var io=fixture("conflict");io.exchange();var before=Files.readAllBytes(io.exports.result());
        var failed=C8NativeRobotSide.expectedResult(io.h).deepCopy();((tools.jackson.databind.node.ObjectNode)failed).put("status","FAILED").putNull("output").put("error","actual failure fixture");
        var ack=Files.readString(io.exports.ack());
        assertThatThrownBy(()->io.exports.acknowledged(failed,ack)).hasMessage("C8_EXPORT_CONFLICT");assertThat(Files.readAllBytes(io.exports.result())).isEqualTo(before);
        var existing=fixture("existing");Files.writeString(existing.exports.command(),"foreign evidence");
        assertThatThrownBy(()->existing.exports.commandPublished(existing.h.path("command").toString())).hasMessage("C8_EXPORT_WRITE_UNCONFIRMED");
        assertThat(Files.readString(existing.exports.command())).isEqualTo("foreign evidence");
    }
    @Test void ackCannotBeExportedBeforeCommitOrWithoutActualInboundFrame() throws Exception {
        var io=fixture("commit");io.exchange();var result=JSON.readTree(Files.readString(io.exports.result()));var ack=Files.readString(io.exports.ack());
        org.springframework.transaction.support.TransactionSynchronizationManager.setActualTransactionActive(true);
        try {assertThatThrownBy(()->io.exports.acknowledged(result,ack)).hasMessage("C8_ACK_BEFORE_COMMIT");}
        finally {org.springframework.transaction.support.TransactionSynchronizationManager.setActualTransactionActive(false);}
        assertThatThrownBy(()->io.exports.acknowledged(null,ack)).hasMessage("C8_EXPORT_ACK_WITHOUT_RESULT");
    }
}
