package com.hsmibot.c7;

import tools.jackson.databind.JsonNode;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import static com.hsmibot.c7.C7Support.*;

/** Durable, private, one-use Backend run scope. Never opens or rewrites a C7 attempt. */
final class C8Attempt {
    final Path state;
    private C8Attempt(Path state){this.state=state;}
    static C8Attempt reserve(Path state) throws Exception {
        require(!Files.isSymbolicLink(state),"C8_STATE_SYMLINK");
        state=state.toRealPath();
        require(!state.startsWith(Path.of("").toRealPath())&&state.getFileName().toString().startsWith("hsmibot-c8-"),"C8_FRESH_EXTERNAL_STATE_REQUIRED");
        for(Path parent=state;parent!=null;parent=parent.getParent())
            require(!Files.exists(parent.resolve(".git")),"C8_STATE_INSIDE_GIT");
        require(Files.getPosixFilePermissions(state).equals(PosixFilePermissions.fromString("rwx------")),"C8_STATE_PERMISSIONS");
        try(var files=Files.list(state)){require(files.findAny().isEmpty(),"C8_STATE_ALREADY_USED");}
        var marker=state.resolve("c8-attempt.json");
        Files.createFile(marker,PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        // Even an interrupted/empty marker consumes the attempt. Never delete it to try again.
        write(marker,JSON.createObjectNode().put("state","RESERVED").put("at",Instant.now().toString()));
        return new C8Attempt(state);
    }
    void fixture(Fixture f) {
        try {
            require(!Files.exists(state.resolve("c8-scope.json")),"C8_SCOPE_ALREADY_RECORDED");
            write(state.resolve("c8-scope.json"),JSON.createObjectNode().put("ownerAccountId",f.owner())
                    .put("robotDatabaseId",f.robot()).put("workflowId",f.workflow()));
        }catch(Exception e){throw new IllegalStateException("C8_SCOPE_WRITE_FAILED");}
    }
    void handoff(JsonNode h) throws Exception {
        C8Session.validateCommand(h);
        require(!Files.exists(state.resolve("c8-handoff.json")),"C8_HANDOFF_ALREADY_RECORDED");
        write(state.resolve("c8-handoff.json"),h);
    }
    void cleanup(boolean fenced) throws Exception {
        write(state.resolve("c8-cleanup.json"),JSON.createObjectNode().put("state",fenced?"BACKEND_FENCED":"CLEANUP_REQUIRED")
                .put("at",Instant.now().toString()));
    }
}
