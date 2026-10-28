package com.hsmibot.c7;

import com.hsmibot.workflow.mqtt.MqttContract;
import tools.jackson.databind.JsonNode;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.*;
import static com.hsmibot.c7.C7Support.*;
import static com.hsmibot.c7.C8NativeRobotSide.*;

/** Observes actual production wire calls, never constructs result/ACK evidence. Test scope only. */
final class C8PayloadExports {
    private final Path directory;
    private final Map<String,JsonNode> written=new HashMap<>();
    private final MqttContract contract=new MqttContract(JSON);
    private JsonNode handoff;
    C8PayloadExports(C8Attempt attempt){directory=attempt.state;}
    Path command(){return directory.resolve("command.json");}
    Path result(){return directory.resolve("result.json");}
    Path ack(){return directory.resolve("ack.json");}
    synchronized void bind(JsonNode h) {
        C8Session.validateCommand(h);require(handoff==null,"C8_EXPORT_SCOPE_ALREADY_BOUND");handoff=h.deepCopy();
    }
    private void scope(JsonNode value) {
        require(handoff!=null,"C8_EXPORT_SCOPE_UNBOUND");
        for(String key:List.of("commandId","workflowRunId","stepRunId"))
            require(integer(value.path(key))==integer(handoff.path(key)),"C8_EXPORT_SCOPE");
    }
    JsonNode inbound(byte[] raw) {return contract.parse(raw,"STEP_RESULT");}
    synchronized void commandPublished(String raw) {
        var value=parse(raw);scope(value);require(value.equals(handoff.path("command")),"C8_EXPORT_COMMAND_CHANGED");
        save(command(),value);
    }
    synchronized void acknowledged(JsonNode received,String rawAck) {
        require(!org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive(),"C8_ACK_BEFORE_COMMIT");
        require(received!=null&&written.containsKey("command.json"),"C8_EXPORT_ACK_WITHOUT_RESULT");
        scope(received);var ackValue=parse(rawAck);scope(ackValue);
        require(ackValue.isObject()&&ackValue.propertyNames().equals(Set.of("schemaVersion","type","robotId","commandId","workflowRunId","stepRunId","status"))
                &&ackValue.path("schemaVersion").isIntegralNumber()&&ackValue.path("schemaVersion").asInt()==1
                &&"hsmibot".equals(ackValue.path("robotId").asText())&&"RESULT_ACK".equals(ackValue.path("type").asText())
                &&"ACCEPTED".equals(ackValue.path("status").asText()),"C8_EXPORT_ACK_INVALID");
        save(result(),received);save(ack(),ackValue);
    }
    private void save(Path path,JsonNode value) {
        var canonical=sorted(value);
        if(written.containsKey(path.getFileName().toString())) {
            require(written.get(path.getFileName().toString()).equals(canonical),"C8_EXPORT_CONFLICT");
            verify(path,canonical);return;
        }
        Path temporary=null;
        try {
            temporary=Files.createTempFile(directory,".c8-export-",".json",PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
            Files.writeString(temporary,canonical.toString()+"\n",StandardCharsets.UTF_8);
            try(var channel=FileChannel.open(temporary,StandardOpenOption.WRITE)){channel.force(true);}
            // Same-directory hard link is atomic and cannot replace an existing/foreign artifact.
            Files.createLink(path,temporary);written.put(path.getFileName().toString(),canonical.deepCopy());
        }catch(Exception e){throw new IllegalStateException("C8_EXPORT_WRITE_UNCONFIRMED",e);}
        finally{if(temporary!=null)try{Files.deleteIfExists(temporary);}catch(Exception ignored){}}
    }
    private void verify(Path path,JsonNode expected) {
        try {require(parse(Files.readString(privateFile(path))).equals(expected),"C8_EXPORT_CHANGED");}
        catch(RuntimeException e){throw e;}
        catch(Exception e){throw new IllegalStateException("C8_EXPORT_MISSING",e);}
    }
    synchronized boolean complete() {
        if(written.size()!=3)return false;
        for(var entry:written.entrySet())verify(directory.resolve(entry.getKey()),entry.getValue());
        // FAILED frames are exported too, but never qualify as successful acceptance.
        require("SUCCEEDED".equals(written.get("result.json").path("status").asText()),"C8_EXPORT_RESULT_FAILED");
        return true;
    }
}
