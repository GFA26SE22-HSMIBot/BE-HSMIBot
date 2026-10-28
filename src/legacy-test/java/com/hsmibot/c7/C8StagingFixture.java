package com.hsmibot.c7;

import com.hsmibot.auth.dto.AuthRequests;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import tools.jackson.databind.JsonNode;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import static com.hsmibot.c7.C7Support.*;

/** Explicit staging-only inserts. No Spring startup, token issuance, account mutation or run creation. */
public final class C8StagingFixture {
    static final String LABEL="C8 WAIT fixture ";
    static AuthRequests.Login login(JsonNode n) {
        require(n.isObject()&&n.path("email").isTextual()&&n.path("password").isTextual(),"C8_NORMAL_LOGIN_FILE_REQUIRED");
        var login=new AuthRequests.Login(n.path("email").asText(),n.path("password").asText());
        try(var factory=jakarta.validation.Validation.buildDefaultValidatorFactory()) {
            require(factory.getValidator().validate(login).isEmpty(),"C8_INVALID_LOGIN_INPUT");
        }
        return login;
    }
    static long owner(Connection db,AuthRequests.Login login) throws Exception {
        try(var s=db.prepareStatement("select account_id,password_hash,status,email_verified_at,system_role from account where email=?")) {
            s.setString(1,login.email());try(var r=s.executeQuery()) {
                require(r.next(),"C8_EXISTING_LOGIN_USER_REQUIRED");long id=r.getLong(1);String hash=r.getString(2);
                require("ACTIVE".equals(r.getString(3))&&r.getObject(4)!=null&&"USER".equals(r.getString(5)),"C8_VERIFIED_USER_REQUIRED");
                require(hash!=null&&new BCryptPasswordEncoder(12).matches(login.password(),hash),"C8_EXISTING_PASSWORD_REQUIRED");
                require(!r.next(),"C8_AMBIGUOUS_OWNER");return id;
            }
        }
    }
    static long row(Connection db,String sql,Object... values) throws Exception {
        try(var s=db.prepareStatement(sql,Statement.RETURN_GENERATED_KEYS)) {
            for(int i=0;i<values.length;i++)s.setObject(i+1,values[i]);require(s.executeUpdate()==1,"C8_FIXTURE_INSERT_FAILED");
            try(var r=s.getGeneratedKeys()){require(r.next(),"C8_FIXTURE_ID_MISSING");return r.getLong(1);}
        }
    }
    static void idle(Connection db) throws Exception {
        require(count(db,"select count(*) from workflow_run where status not in ('SUCCEEDED','FAILED','CANCELED')")==0
                &&count(db,"select count(*) from gateway_command where status in ('QUEUED','DELIVERED')")==0,"C8_EXISTING_RUNTIME_OWNER");
    }
    static JsonNode find(Connection db,long owner,UUID scope) throws Exception {
        long house;
        try(var s=db.prepareStatement("select house_id,owner_account_id,status from house where house_name=?")) {
            s.setString(1,LABEL+scope);try(var r=s.executeQuery()) {
                if(!r.next())return null;house=r.getLong(1);
                require(r.getLong(2)==owner&&"ACTIVE".equals(r.getString(3))&&!r.next(),"C8_FIXTURE_SCOPE_CONFLICT");
            }
        }
        String query="select r.robot_id,w.workflow_id,s.param_in from robot r join workflow w on w.house_id=r.house_id join workflow_task t on t.workflow_id=w.workflow_id join task_step s on s.workflow_task_id=t.workflow_task_id where r.house_id=? and r.serial_number=? and r.robot_name='hsmibot' and r.status='OFFLINE' and r.current_map_id is null and r.current_zone_id is null and w.workflow_key=? and w.created_by_account_id=? and w.status='DRAFT' and w.is_template=false and t.status='ENABLED' and t.sequence_no=1 and s.status='ENABLED' and s.sequence_no=1 and s.step_type='CONDITION' and s.action='WAIT' and s.timeout_seconds=120 and s.retry_count=0 and s.retry_delay_seconds=0";
        long robot,workflow;
        try(var s=db.prepareStatement(query)) {
            s.setLong(1,house);s.setString(2,"C8-"+scope);s.setObject(3,scope);s.setLong(4,owner);
            try(var r=s.executeQuery()) {
                require(r.next(),"C8_FIXTURE_CHANGED");robot=r.getLong(1);workflow=r.getLong(2);
                require(JSON.readTree(r.getString(3)).equals(JSON.readTree("{\"duration_seconds\":1}"))&&!r.next(),"C8_FIXTURE_CHANGED");
            }
        }
        require(number(db,"select count(*) from robot where house_id=?",house)==1
                &&number(db,"select count(*) from workflow where house_id=?",house)==1
                &&number(db,"select count(*) from workflow_task where workflow_id=?",workflow)==1
                &&number(db,"select count(*) from task_step where workflow_task_id in (select workflow_task_id from workflow_task where workflow_id=?)",workflow)==1
                &&number(db,"select count(*) from house_member where house_id=?",house)==1
                &&number(db,"select count(*) from house_member where house_id=? and account_id="+owner+" and role='OWNER' and status='ACTIVE'",house)==1
                &&number(db,"select count(*) from away_mode where house_id=? and enabled=false and movement_detection_enabled=false and intrusion_detection_enabled=false and fire_detection_enabled=false and notification_enabled=false",house)==1,"C8_FIXTURE_CHANGED");
        require(number(db,"select count(*) from workflow_run where workflow_id=?",workflow)==0,"C8_FIXTURE_ALREADY_USED");
        return JSON.createObjectNode().put("scope",scope.toString()).put("houseId",house).put("ownerAccountId",owner).put("robotDatabaseId",robot).put("workflowId",workflow);
    }
    static long number(Connection db,String query,long id) throws Exception {
        try(var s=db.prepareStatement(query)){s.setLong(1,id);try(var r=s.executeQuery()){require(r.next(),"C8_FIXTURE_QUERY_FAILED");return r.getLong(1);}}
    }
    /** Caller owns canonical lock and transaction; repeats only validate this same unused scope. */
    static JsonNode provision(Connection db,AuthRequests.Login login,UUID scope) throws Exception {
        idle(db);long owner=owner(db,login);var existing=find(db,owner,scope);if(existing!=null)return existing;
        long house=row(db,"insert into house(house_name,status,owner_account_id,created_at,updated_at) values (?,'ACTIVE',?,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)",LABEL+scope,owner);
        row(db,"insert into house_member(house_id,account_id,display_name,role,status,joined_at,created_at,updated_at) values (?,?,'C8 staging owner','OWNER','ACTIVE',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)",house,owner);
        row(db,"insert into away_mode(house_id,timezone,enabled,movement_detection_enabled,intrusion_detection_enabled,fire_detection_enabled,notification_enabled,created_at,updated_at) values (?,'Asia/Ho_Chi_Minh',false,false,false,false,false,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)",house);
        row(db,"insert into robot(house_id,robot_name,serial_number,status,created_at,updated_at) values (?,'hsmibot',?,'OFFLINE',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)",house,"C8-"+scope);
        long workflow=row(db,"insert into workflow(house_id,workflow_key,version_no,variable_contract,created_by_account_id,workflow_name,workflow_type,status,is_template,created_at,updated_at) values (?,?,1,JSON '{}',?,'C8 one second WAIT','MQTT_WAIT','DRAFT',false,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)",house,scope,owner);
        long task=row(db,"insert into workflow_task(workflow_id,task_name,task_type,sequence_no,is_required,status,created_at,updated_at) values (?,'C8 WAIT','SEQUENCE',1,true,'ENABLED',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)",workflow);
        row(db,"insert into task_step(workflow_task_id,step_name,step_type,action,sequence_no,status,timeout_seconds,retry_count,retry_delay_seconds,param_in,static_config,input_contract,output_mapping,created_at,updated_at) values (?,'C8 one second WAIT','CONDITION','WAIT',1,'ENABLED',120,0,0,?,JSON '{\"schemaVersion\":1,\"durationSeconds\":1}',JSON '{}',JSON '{}',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)",task,"{\"duration_seconds\":1}");
        return find(db,owner,scope);
    }
    static void execute(Path config,boolean apply) throws Exception {
        config=C8Runtime.owned(config);var n=readJson(config);UUID scope=UUID.fromString(n.path("scope").asText());
        // Existing canonical URL/owner/private-path checks and source-backed V1–V39 checksum validation.
        var c=new Config(config);C8Runtime.owned(c.path("dbProperties"));
        var login=login(readJson(C8Runtime.owned(Path.of(n.path("loginFile").asText()))));
        DriverManager.setLoginTimeout(5);inspect(c);
        try(var db=connect(c)) {
            C8Backend.claim(db);db.setReadOnly(!apply);db.setAutoCommit(false);
            try {
                idle(db);long owner=owner(db,login);var existing=find(db,owner,scope);
                Path receipt=c.state.resolve("fixture.json");
                if(Files.exists(receipt))require(existing!=null&&readJson(C8Runtime.owned(receipt)).equals(existing),"C8_FIXTURE_RECEIPT_CONFLICT");
                if(!apply) {
                    System.out.println("C8_FIXTURE_PLAN ownerAccountId="+owner+" scope="+scope+" inserts="+(existing==null?7:0)+" accountWrites=0 runtimeWrites=0");db.rollback();return;
                }
                var fixture=provision(db,login,scope);
                db.commit(); // A lost response is reconciled only by find(scope), never by a new scope/replay.
                if(Files.exists(receipt))require(readJson(C8Runtime.owned(receipt)).equals(fixture),"C8_FIXTURE_RECEIPT_CONFLICT");
                else write(receipt,fixture);
                System.out.println("C8_FIXTURE_PROVISIONED "+fixture+"; no run/stepRun/command created; normal login still required");
            }catch(Exception e){db.rollback();throw e;}
        }
    }
    public static void main(String[] args) {
        try {
            require(args.length>=2&&Set.of("plan","apply").contains(args[0]),"C8_FIXTURE_USAGE");boolean apply=args[0].equals("apply");
            require(apply?args.length==3&&args[2].equals("--approve-staging-writes"):args.length==2,"C8_STAGING_WRITE_APPROVAL_REQUIRED");
            execute(Path.of(args[1]),apply);
        }catch(Throwable e){
            String code=e instanceof IllegalStateException&&e.getMessage()!=null&&e.getMessage().matches("[A-Z0-9_]+")?e.getMessage():"C8_FIXTURE_UNVERIFIED";
            System.err.println(code+"; preserve scope and receipt; never change C7/account data or retry with a new scope");System.exit(2);
        }
    }
}
