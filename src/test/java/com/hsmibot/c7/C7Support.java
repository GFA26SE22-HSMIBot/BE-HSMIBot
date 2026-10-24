package com.hsmibot.c7;

import org.flywaydb.core.Flyway;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.sql.*;
import java.time.*;
import java.security.*;
import java.security.cert.CertificateFactory;
import java.util.*;

/** Test harness only. No MQTT client, migration, repair, or access to any other database. */
final class C7Support {
    static final JsonMapper JSON=new JsonMapper();
    static final String URI="ssl://hsmibot.tailefcec3.ts.net:8883";
    static final String DB="hsmibot_mqtt_integration_c41";
    static final String URL="jdbc:postgresql://127.0.0.1:55432/"+DB;
    static final String PREFIX="hsmibot/v1/robots/hsmibot/";
    static void require(boolean condition,String code){if(!condition)throw new IllegalStateException(code);}
    static Path privateFile(Path path) throws Exception {
        require(Files.isRegularFile(path)&&!Files.isSymbolicLink(path),"MISSING_PRIVATE_FILE");
        var p=path.toRealPath();
        require(!p.startsWith(Path.of("").toRealPath()),"PRIVATE_ARTIFACT_INSIDE_REPOSITORY");
        var permissions=Files.getPosixFilePermissions(p);
        require(permissions.stream().noneMatch(x->x.name().startsWith("GROUP_")||x.name().startsWith("OTHERS_")),"PRIVATE_FILE_PERMISSIONS");
        return p;
    }
    static JsonNode readJson(Path p) throws Exception {try{return JSON.readTree(Files.readString(p));}catch(Exception e){throw new IllegalStateException("INVALID_PRIVATE_JSON");}}
    static Properties properties(Path p) throws Exception {var props=new Properties();try(var r=Files.newBufferedReader(privateFile(p))){props.load(r);}return props;}
    static final class Config {
        final JsonNode n; final Path file,state; final Properties db;
        Config(Path file) throws Exception {
            this.file=privateFile(file);n=readJson(this.file);require(n.isObject(),"INVALID_CONFIG");
            state=Path.of(text("stateDirectory")).toRealPath();
            require(!state.startsWith(Path.of("").toRealPath()),"STATE_INSIDE_REPOSITORY");
            require(Files.getPosixFilePermissions(state).equals(PosixFilePermissions.fromString("rwx------")),"STATE_PERMISSIONS");
            db=properties(Path.of(text("dbProperties")));
            validateUrl(db.getProperty("DB_URL"));
            require("hsmibot_mqtt_c41".equals(db.getProperty("DB_USERNAME")),"WRONG_DATABASE_OWNER");
            require(db.getProperty("DB_PASSWORD")!=null&&!db.getProperty("DB_PASSWORD").isBlank(),"MISSING_DATABASE_PASSWORD");
        }
        String text(String k){var v=n.path(k);require(v.isTextual()&&!v.asText().isBlank(),"MISSING_CONFIG_"+k);return v.asText();}
        Path path(String k){return Path.of(text(k));}
        int port(){int p=n.path("serverPort").asInt();require(p>=1024&&p<=65535,"INVALID_HTTP_PORT");return p;}
    }
    static void validateUrl(String url){require(URL.equals(url),"WRONG_DATABASE_URL");}
    static Connection connect(Config c) throws Exception {
        validateUrl(c.db.getProperty("DB_URL"));
        var db=DriverManager.getConnection(URL,c.db.getProperty("DB_USERNAME"),c.db.getProperty("DB_PASSWORD"));
        try(var s=db.createStatement();var r=s.executeQuery("select current_database(),current_schema(),(select rolsuper from pg_roles where rolname=current_user)")){
            require(r.next()&&DB.equals(r.getString(1))&&"public".equals(r.getString(2))&&!r.getBoolean(3),"DATABASE_IDENTITY_MISMATCH");
        }catch(Exception e){db.close();throw e;}
        return db;
    }
    static long count(Connection c,String query) throws Exception {try(var s=c.createStatement();var r=s.executeQuery(query)){r.next();return r.getLong(1);}}
    static ObjectNode inspect(Config c) throws Exception {
        try(var db=connect(c)) {
            db.setReadOnly(true);db.setAutoCommit(false);
            require(count(db,"select count(*) from flyway_schema_history where success") ==39,"MIGRATION_COUNT");
            require(count(db,"select count(*) from flyway_schema_history where not success")==0,"FAILED_MIGRATION");
            var applied=new HashMap<String,Integer>();
            try(var s=db.createStatement();var r=s.executeQuery("select version,checksum from flyway_schema_history")){while(r.next())applied.put(r.getString(1),r.getInt(2));}
            // Resolve committed resources against H2 metadata only: never migrate the selected PostgreSQL DB.
            var expected=Flyway.configure().dataSource("jdbc:h2:mem:c7_discovery","sa","").locations("classpath:db/migration").load().info().all();
            require(expected.length==39,"UNEXPECTED_MIGRATION_INVENTORY");
            for(var migration:expected)require(Objects.equals(applied.get(migration.getVersion().getVersion()),migration.getChecksum()),"MIGRATION_CHECKSUM_MISMATCH");
            var result=JSON.createObjectNode().put("database",DB).put("migrationVersion",39)
                    .put("accounts",count(db,"select count(*) from account"))
                    .put("robots",count(db,"select count(*) from robot"))
                    .put("workflowRuns",count(db,"select count(*) from workflow_run"))
                    .put("commands",count(db,"select count(*) from gateway_command"));
            require(count(db,"select count(*) from mission")==0,"EXISTING_MISSION");
            require(count(db,"select count(*) from schedule")==0,"EXISTING_SCHEDULE");
            db.rollback();return result;
        }
    }
    static void requireEmptyRuntime(Config c) throws Exception {
        var result=inspect(c);require(result.path("workflowRuns").asLong()==0&&result.path("commands").asLong()==0,"EXISTING_RUNTIME_REQUIRES_REVIEW");
    }
    static String fingerprint() throws Exception {
        var files=new ArrayList<Path>();
        for(String root:List.of("src/main","src/test/java/com/hsmibot/c7"))try(var walk=Files.walk(Path.of(root))){files.addAll(walk.filter(Files::isRegularFile).toList());}
        files.add(Path.of("pom.xml"));files.add(Path.of("scripts/c7.py"));files.sort(Comparator.comparing(Path::toString));
        var digest=MessageDigest.getInstance("SHA-256");
        for(Path p:files){digest.update((p+"\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));digest.update(Files.readAllBytes(p));}
        return HexFormat.of().formatHex(digest.digest());
    }
    static void write(Path file,JsonNode data) throws Exception {
        if(!Files.exists(file))Files.createFile(file,PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        Files.writeString(privateFile(file),data.toPrettyString()+"\n");
    }
    static void offlineStamp(Config c) throws Exception {
        inspect(c);write(c.state.resolve("offline-passed.json"),JSON.createObjectNode().put("sourceFingerprint",fingerprint()).put("at",Instant.now().toString()));
    }
    static void liveGate(Config c) throws Exception {
        var stamp=readJson(privateFile(c.state.resolve("offline-passed.json")));
        require(fingerprint().equals(stamp.path("sourceFingerprint").asText()),"OFFLINE_TESTS_STALE");
        require(Instant.parse(stamp.path("at").asText()).isAfter(Instant.now().minusSeconds(86400)),"OFFLINE_TESTS_EXPIRED");
        require(c.n.path("exclusiveBackendConfirmed").isBoolean()&&c.n.path("exclusiveBackendConfirmed").asBoolean(),"EXCLUSIVE_BACKEND_NOT_CONFIRMED");
        require(URI.equals(c.text("brokerUri")),"WRONG_BROKER");
        var ready=readJson(privateFile(c.path("mockReadyFile")));
        require(ready.path("ready").asBoolean()&&URI.equals(ready.path("brokerUri").asText())&&"hsmibot".equals(ready.path("robotId").asText())
                &&"CONDITION/WAIT:1".equals(ready.path("capability").asText()),"MOCK_NOT_READY");
        require(Instant.parse(ready.path("at").asText()).isAfter(Instant.now().minusSeconds(600)),"MOCK_READINESS_STALE");
        require(!Files.exists(c.path("mockEvidenceFile")),"STALE_MOCK_EVIDENCE");
        var credentials=readJson(privateFile(c.path("credentialFile")));
        require("hsmibot-backend-active".equals(credentials.path("username").asText()),"WRONG_MQTT_PRINCIPAL");
        var password=credentials.path("password");
        require(password.isTextual()&&!password.asText().isBlank()&&!password.asText().startsWith("$7$")&&!password.asText().startsWith("$6$"),"RAW_MQTT_PASSWORD_REQUIRED");
        java.security.cert.Certificate ca;
        try(var input=Files.newInputStream(c.path("caCertificate"))){ca=CertificateFactory.getInstance("X.509").generateCertificate(input);}
        var hash=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(ca.getEncoded()));
        require(hash.equalsIgnoreCase(c.text("caSha256").replace(":","")),"CA_FINGERPRINT_MISMATCH");
        var store=KeyStore.getInstance("PKCS12");String storePassword=Files.readString(privateFile(c.path("trustStorePasswordFile"))).stripTrailing();
        try(var in=Files.newInputStream(privateFile(c.path("trustStore")))){store.load(in,storePassword.toCharArray());}
        boolean found=false;for(var aliases=store.aliases();aliases.hasMoreElements();)if(ca.equals(store.getCertificate(aliases.nextElement())))found=true;
        require(found,"CA_NOT_IN_TRUSTSTORE");
        var bootstrap=properties(c.path("bootstrapProperties"));
        for(String key:List.of("JWT_SECRET","EMAIL_OTP_SECRET","HSMIBOT_ADMIN_EMAIL","HSMIBOT_ADMIN_PASSWORD"))
            require(bootstrap.getProperty(key)!=null&&!bootstrap.getProperty(key).isBlank(),"MISSING_BOOTSTRAP_SECRET");
        c.port();requireEmptyRuntime(c);
    }
    record Fixture(long owner,long robot,long workflow){}
    static long insert(Connection c,String sql,Object...values) throws Exception {
        try(var s=c.prepareStatement(sql)){for(int i=0;i<values.length;i++)s.setObject(i+1,values[i]);try(var r=s.executeQuery()){require(r.next(),"FIXTURE_INSERT_FAILED");return r.getLong(1);}}
    }
    static Fixture fixture(Config cfg) throws Exception {
        requireEmptyRuntime(cfg);
        try(var c=connect(cfg)) {
            c.setAutoCommit(false);
            Fixture f=fixtureInto(c);c.commit();return f;
        }
    }
    static Fixture fixtureInto(Connection c) throws Exception {
            long owner=insert(c,"insert into account(email,full_name,status,system_role,email_verified_at,created_at,updated_at) values(?,'C7 isolated test owner','ACTIVE','USER',now(),now(),now()) returning account_id","c7-"+UUID.randomUUID()+"@example.test");
            long house=insert(c,"insert into house(owner_account_id,house_name,status,created_at,updated_at) values(?,'C7 WAIT fixture','ACTIVE',now(),now()) returning house_id",owner);
            insert(c,"insert into house_member(house_id,account_id,role,status,display_name,joined_at,created_at,updated_at) values(?,?,'OWNER','ACTIVE','C7 test owner',now(),now(),now()) returning house_member_id",house,owner);
            long robot=insert(c,"insert into robot(house_id,robot_name,serial_number,status,created_at,updated_at) values(?,'hsmibot',?,'OFFLINE',now(),now()) returning robot_id",house,"C7-"+UUID.randomUUID());
            long workflow=insert(c,"insert into workflow(house_id,workflow_key,version_no,variable_contract,created_by_account_id,updated_by_account_id,workflow_name,workflow_type,version,status,is_template,created_at,updated_at) values(?,?::uuid,1,'{}'::jsonb,?,?,'C7 one second WAIT','MQTT_WAIT','1','ACTIVE',false,now(),now()) returning workflow_id",house,UUID.randomUUID().toString(),owner,owner);
            long task=insert(c,"insert into workflow_task(workflow_id,task_name,task_type,sequence_no,is_required,status,created_at,updated_at) values(?,'C7 WAIT task','SEQUENCE',1,true,'ENABLED',now(),now()) returning workflow_task_id",workflow);
            insert(c,"insert into task_step(workflow_task_id,step_name,step_type,action,sequence_no,param_in,timeout_seconds,retry_count,retry_delay_seconds,status,static_config,input_contract,output_mapping,created_at,updated_at) values(?,'C7 WAIT one second','CONDITION','WAIT',1,'{\"duration_seconds\":1}',120,0,0,'ENABLED','{\"schemaVersion\":1,\"durationSeconds\":1}'::jsonb,'{}'::jsonb,'{}'::jsonb,now(),now()) returning task_step_id",task);
            return new Fixture(owner,robot,workflow);
    }
    static ObjectNode committed(Config cfg,long run,long step,long command) throws Exception {
        try(var c=connect(cfg)) {
            c.setReadOnly(true);c.setAutoCommit(false);
            try(var s=c.prepareStatement("select r.status,t.status,s.status,s.output_data,g.status,g.attempts,(select count(*) from gateway_message where message_id=?),(select count(*) from gateway_message where message_id=?) from gateway_command g join step_run s on s.step_run_id=g.step_run_id join task_run t on t.task_run_id=s.task_run_id join workflow_run r on r.run_id=t.workflow_run_id where g.command_id=? and s.step_run_id=? and r.run_id=?")) {
                s.setString(1,"mqtt:received:"+command);s.setString(2,"mqtt:result:"+command);s.setLong(3,command);s.setLong(4,step);s.setLong(5,run);
                try(var r=s.executeQuery()){require(r.next(),"MISSING_COMMITTED_RESULT");
                    require("SUCCEEDED".equals(r.getString(1))&&"SUCCEEDED".equals(r.getString(2))&&"SUCCEEDED".equals(r.getString(3)),"RESULT_NOT_SUCCEEDED");
                    require(JSON.readTree(r.getString(4)).equals(JSON.readTree("{\"duration_seconds\":1}")),"WRONG_OUTPUT");
                    require("ACKED".equals(r.getString(5))&&r.getInt(6)==1&&r.getInt(7)==1&&r.getInt(8)==1,"OUTBOX_OR_RECEIPTS_NOT_SETTLED");
                }
            }
            require(count(c,"select count(*) from workflow_run")==1&&count(c,"select count(*) from step_run")==1&&count(c,"select count(*) from gateway_command")==1,"DUPLICATE_OR_UNEXPECTED_EXECUTION");
            c.rollback();return JSON.createObjectNode().put("workflowRunId",run).put("stepRunId",step).put("commandId",command).put("committed",true).put("outbox","ACKED");
        }
    }
}
