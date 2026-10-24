package com.hsmibot.c7;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import static com.hsmibot.c7.C7Support.*;
import static org.assertj.core.api.Assertions.*;

class C7SupportTest {
    @TempDir Path dir;
    private Config config() throws Exception {
        dir=dir.toRealPath();Files.setPosixFilePermissions(dir,PosixFilePermissions.fromString("rwx------"));
        Path db=dir.resolve("db.env");Files.writeString(db,"DB_URL="+URL+"\nDB_USERNAME=hsmibot_mqtt_c41\nDB_PASSWORD=test-only\n");Files.setPosixFilePermissions(db,PosixFilePermissions.fromString("rw-------"));
        var n=JSON.createObjectNode().put("dbProperties",db.toString()).put("stateDirectory",dir.toString()).put("brokerUri",URI).put("exclusiveBackendConfirmed",true).put("serverPort",18087)
                .put("mockReadyFile",dir.resolve("ready.json").toString()).put("mockEvidenceFile",dir.resolve("mock-evidence.json").toString());
        Path cfg=dir.resolve("c7.json");Files.writeString(cfg,n.toString());Files.setPosixFilePermissions(cfg,PosixFilePermissions.fromString("rw-------"));return new Config(cfg);
    }
    @Test void legacyRemoteAndOverriddenDatabaseUrlsAreRejectedBeforeConnecting() {
        for(String bad:new String[]{"jdbc:postgresql://127.0.0.1:55432/hsmibot_staging",URL+"?currentSchema=other","jdbc:postgresql://production.example/db",null})
            assertThatThrownBy(()->validateUrl(bad)).hasMessage("WRONG_DATABASE_URL");
    }
    @Test void missingPrivateFilesAndPublicReadableSecretsAreRejected() throws Exception {
        assertThatThrownBy(()->privateFile(dir.resolve("missing"))).hasMessage("MISSING_PRIVATE_FILE");
        Path secret=dir.resolve("public.txt");Files.writeString(secret,"test-only");Files.setPosixFilePermissions(secret,PosixFilePermissions.fromString("rw-r--r--"));
        assertThatThrownBy(()->privateFile(secret)).hasMessage("PRIVATE_FILE_PERMISSIONS");
    }
    @Test void missingOfflineProofBlocksBeforeMockOrNetwork() throws Exception {
        var c=config();assertThatThrownBy(()->liveGate(c)).hasMessage("MISSING_PRIVATE_FILE");
    }
    @Test void staleOfflineProofAndMissingExclusiveConfirmationFailClosed() throws Exception {
        var c=config();write(dir.resolve("offline-passed.json"),JSON.createObjectNode().put("sourceFingerprint","wrong").put("at",Instant.now().toString()));
        assertThatThrownBy(()->liveGate(c)).hasMessage("OFFLINE_TESTS_STALE");
        write(dir.resolve("offline-passed.json"),JSON.createObjectNode().put("sourceFingerprint",fingerprint()).put("at",Instant.now().toString()));
        ((tools.jackson.databind.node.ObjectNode)c.n).put("exclusiveBackendConfirmed",false);
        assertThatThrownBy(()->liveGate(c)).hasMessage("EXCLUSIVE_BACKEND_NOT_CONFIRMED");
    }
    @Test void artifactsDoNotRequireRunningMockButRejectStaleReadiness() throws Exception {
        var c=config();write(dir.resolve("offline-passed.json"),JSON.createObjectNode().put("sourceFingerprint",fingerprint()).put("at",Instant.now().toString()));
        assertThatThrownBy(()->liveGate(c)).hasMessage("MISSING_CONFIG_credentialFile");
        write(dir.resolve("ready.json"),JSON.createObjectNode().put("ready",false));
        assertThatThrownBy(()->liveGate(c)).hasMessage("STALE_MOCK_READINESS");
    }
    @Test void mixedWireIdsAndUnprovenDatabaseAckCannotPassAsGo() {
        assertThatThrownBy(()->C7Backend.ids(JSON.createObjectNode().put("robotId","hsmibot").put("schemaVersion",1).put("workflowRunId",1).put("stepRunId",2).put("commandId",999),1,2,3)).hasMessage("WIRE_ID_MISMATCH");
        var probe=new C7Backend.Probe(null);probe.run=1;probe.step=2;probe.command=3;
        var evidence=JSON.createObjectNode().put("schemaVersion",1).put("robotId","hsmibot").put("workflowRunId",1).put("stepRunId",2).put("commandId",3).put("brokerUri",URI).put("executionCount",2).put("waitElapsedMillis",1000);
        assertThatThrownBy(()->C7Backend.verifyMock(evidence,probe)).hasMessage("MOCK_EXECUTION_NOT_EXACTLY_ONE_WAIT");
        evidence.put("executionCount",1);assertThatThrownBy(()->C7Backend.verifyMock(evidence,probe)).hasMessage("UNEXPECTED_MOCK_MESSAGES");
    }
}
