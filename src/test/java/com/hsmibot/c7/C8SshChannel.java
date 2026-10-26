package com.hsmibot.c7;

import tools.jackson.databind.JsonNode;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import static com.hsmibot.c7.C7Support.*;
import static com.hsmibot.c7.C8BoundedLauncher.*;

/** Real pinned SSH channel to the unchanged Robot launcher. No MQTT client or native cleanup owner. */
final class C8SshChannel implements Channel {
    static final String HOST="hsmibot.tailefcec3.ts.net", ROOT="/home/hsmibot/GFA26SE22-HSMIBot";
    static final String COMMIT="2cb10262faff7060747d91398a734ca988cba530";
    static final String PIN="SHA256:2lkrWt+kUrsahKl8umSyxPP1jIWCBvn37v/y9zSbyuQ";
    private final Path knownHosts;
    private final String inspector;
    private final Launch launch;
    private final C8Processes.Exec exec;
    private final JsonNode hashes;
    private C8Processes.Child child;
    private boolean verified,started,stopAttempted;
    private Reply terminal;
    Completion collected;
    C8SshChannel(Path knownHosts,String inspector,Launch launch,JsonNode hashes,C8Processes.Exec exec) {
        require(inspector.matches("[a-z_][a-z0-9_-]{0,31}")&&!inspector.equals("root")&&!inspector.equals("hsmibot"),"C8_EXISTING_INSPECTION_USER_REQUIRED");
        this.knownHosts=knownHosts;this.inspector=inspector;this.launch=launch;this.hashes=hashes.deepCopy();this.exec=exec;
    }
    static String quote(String arg){return "'"+arg.replace("'","'\\''")+"'";}
    List<String> ssh(String user,List<String> command) {
        var args=new ArrayList<>(List.of("ssh","-o","BatchMode=yes","-o","StrictHostKeyChecking=yes","-o","HostKeyAlgorithms=ssh-ed25519",
                "-o","UserKnownHostsFile="+knownHosts,"-o","GlobalKnownHostsFile=/dev/null","-o","ConnectTimeout=3",
                "-o","ServerAliveInterval=2","-o","ServerAliveCountMax=2","-l",user,HOST));
        args.add("cd "+quote(ROOT)+" && PYTHONPATH=ros2_ws/src/robot_mqtt_gateway "+command.stream().map(C8SshChannel::quote).collect(java.util.stream.Collectors.joining(" ")));return List.copyOf(args);
    }
    Reply call(String user,List<String> command,byte[] input,Duration bound){return exec.call(ssh(user,command),input,bound);}
    Reply python(String user,String code,JsonNode data,Duration bound){return call(user,List.of("python3","-B","-c",code),data.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8),bound);}
    static Reply ok(Reply r){require(r.exit()==0,"C8_REMOTE_OPERATION_UNVERIFIED");return r;}
    public void verifySourceContract() {
        try {privateFile(knownHosts);}catch(Exception e){throw new IllegalStateException("C8_KNOWN_HOSTS_PRIVATE_REQUIRED");}
        var pin=ok(exec.call(List.of("ssh-keygen","-lf",knownHosts.toString(),"-E","sha256"),new byte[0],Duration.ofSeconds(2))).stdout().strip().split("\\s+");
        require(pin.length>=4&&PIN.equals(pin[1])&&"(ED25519)".equals(pin[pin.length-1]),"C8_SSH_PIN_MISMATCH");
        var proof=JSON.createObjectNode().put("commit",COMMIT).set("files",hashes);
        double before=Instant.now().toEpochMilli()/1000.0;
        var sourceReply=ok(python("hsmibot",SOURCE_CHECK,proof,Duration.ofSeconds(5)));
        double remote=JSON.readTree(sourceReply.stdout()).path("utc").asDouble();
        require(Double.isFinite(remote)&&remote>=before-2&&remote<=Instant.now().toEpochMilli()/1000.0+2,"C8_ROBOT_CLOCK_SKEW");
        // Inspect only the reviewed, staged pure-WAIT closure; never normal ROS/hardware packages.
        var staged=JSON.createObjectNode();String prefix="ros2_ws/src/robot_agent/";
        for(var e:hashes.properties())if(e.getKey().startsWith(prefix+"robot_agent/"))staged.set("/tmp/hsmibot-c8-agent-source/"+e.getKey().substring(prefix.length()),e.getValue());
        for(var entry:Map.of("ops/mqtt/c8-agent.sh","/tmp/hsmibot-c8-agent.sh","ops/mqtt/c8_agent_owner.py","/tmp/hsmibot-c8-agent-owner.py","ops/mqtt/cyclonedds.c8.xml","/tmp/hsmibot-c8-cyclonedds.xml").entrySet())staged.set(entry.getValue(),hashes.path(entry.getKey()));
        var stageArgs=List.of("docker","exec","-i","-u","ubuntu",launch.ros(),"python3","-B","-c",STAGE_CHECK);
        ok(call("hsmibot",stageArgs,staged.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8),Duration.ofSeconds(3)));
        require("10001".equals(ok(call(inspector,List.of("python3","-B","-c",INSPECTOR_CHECK,launch.stateDirectory()),new byte[0],Duration.ofSeconds(3))).stdout().strip()),"C8_INSPECTOR_UID_MISMATCH");
        verified=true;
    }
    public void verifyCustody(Launch l){require(verified&&launch.equals(l)&&(!started||terminal!=null||(child!=null&&child.alive())),"C8_LAUNCHER_CUSTODY_LOST");}
    public void start(List<String> argv,Duration bound){require(verified&&!started,"C8_NO_LAUNCH_RETRY");started=true;child=exec.start(ssh("hsmibot",argv),new byte[0]);}
    public Capture capture(Duration bound) {
        require(started&&child!=null,"C8_LAUNCHER_NOT_STARTED");
        var request=JSON.createObjectNode().put("directory",launch.evidence());
        var files=JSON.readTree(ok(python("hsmibot",READ_ARTIFACTS,request,bound)).stdout());
        return new Capture(child.alive(),new String(child.output(),java.nio.charset.StandardCharsets.UTF_8),text(files,"before.json"),text(files,"agent-owner.json"),text(files,"owners.json"),text(files,"ready.json"),Instant.now());
    }
    static String text(JsonNode n,String key){return n.path(key).isNull()?null:n.path(key).asText();}
    public Reply ready(List<String> argv,Duration bound){return call("hsmibot",argv,new byte[0],bound);}
    public void stop(String directory,byte[] bytes,Duration bound){
        require(!stopAttempted&&launch.evidence().equals(directory)&&Arrays.equals(bytes,new byte[]{'S','T','O','P','\n'}),"C8_NO_STOP_RETRY");stopAttempted=true;
        ok(python("hsmibot",STOP,JSON.createObjectNode().put("directory",directory),bound));
    }
    public Reply awaitStopped(Duration bound) {
        require(child!=null,"C8_LAUNCHER_NOT_STARTED");int exit=child.await(bound);
        var files=JSON.readTree(ok(python("hsmibot",READ_ARTIFACTS,JSON.createObjectNode().put("directory",launch.evidence()),Duration.ofSeconds(1))).stdout());
        terminal=new Reply(exit,text(files,"run.json"));return terminal;
    }
    public CollectionPaths collectionPaths(Launch l,C8PayloadExports exports) {
        require(terminal!=null&&l.equals(launch),"C8_LAUNCHER_NOT_STOPPED");
        exports(exports);
        String base=launch.evidence();return new CollectionPaths(base,base+"/backend-command.json",base+"/backend-result.json",base+"/backend-ack.json",base+"/journal-inspection.json");
    }
    public Completion complete(List<String> inspection,List<String> collect,Duration cleanup,Duration bound) {
        require(terminal!=null&&terminal.exit()==0,"C8_LAUNCHER_EXIT_UNCONFIRMED");
        long deadline=System.nanoTime()+bound.toNanos();
        var inspected=ok(call(inspector,inspection,new byte[0],remaining(deadline)));
        var request=JSON.createObjectNode().put("directory",launch.evidence());var files=request.putObject("files");
        files.put("journal-inspection.json",inspected.stdout());
        for(int i=0;i<collect.size();i++) {
            String flag=collect.get(i);
            if(Set.of("--backend-command","--backend-result","--backend-ack").contains(flag)) {
                String name=Path.of(collect.get(++i)).getFileName().toString();
                require(pendingExports!=null&&pendingExports.containsKey(name),"C8_EXPORT_TRANSFER_MISSING");files.put(name,pendingExports.get(name));
            }
        }
        ok(python("hsmibot",WRITE_EXPORTS,request,remaining(deadline)));
        var result=call("hsmibot",collect,new byte[0],remaining(deadline));
        collected=new Completion(terminal.exit(),terminal.stdout(),inspected.exit(),result.exit(),result.stdout());return collected;
    }
    private Map<String,String> pendingExports;
    /** Raw actual files are read only after complete() verifies all three production observations. */
    void exports(C8PayloadExports exports) {
        require(exports.complete(),"C8_EXPORT_TRANSFER_INCOMPLETE");
        try {pendingExports=Map.of("backend-command.json",Files.readString(privateFile(exports.command())),"backend-result.json",Files.readString(privateFile(exports.result())),"backend-ack.json",Files.readString(privateFile(exports.ack())));}
        catch(Exception e){throw new IllegalStateException("C8_EXPORT_TRANSFER_UNVERIFIED");}
    }
    static Duration remaining(long deadline){long n=deadline-System.nanoTime();require(n>0,"C8_COLLECTION_TIMEOUT");return Duration.ofNanos(n);}
    static final String SOURCE_CHECK="""
import hashlib,json,os,pathlib,subprocess,sys,time,importlib.metadata
q=json.load(sys.stdin)
assert os.getuid()!=0
assert importlib.metadata.version('jsonschema')=='4.19.2'
assert subprocess.check_output(['git','rev-parse','HEAD'],text=True).strip()==q['commit']
for name,digest in q['files'].items():
 p=pathlib.Path(name);assert not p.is_symlink() and p.is_file() and hashlib.sha256(p.read_bytes()).hexdigest()==digest
print(json.dumps({'utc':time.time()}))
""";
    static final String INSPECTOR_CHECK="""
import importlib.metadata,os,pathlib,stat,sys
from robot_mqtt_gateway.observation import inspect_ack
assert os.getuid()==10001 and importlib.metadata.version('jsonschema')=='4.19.2'
p=pathlib.Path(sys.argv[1]);s=p.lstat()
assert p.is_absolute() and p.resolve()==p and stat.S_ISDIR(s.st_mode) and s.st_uid==10001 and s.st_mode&0o077==0 and os.access(p,os.R_OK|os.X_OK)
print(os.getuid())
""";
    static final String STAGE_CHECK="""
import hashlib,json,pathlib,sys
for name,digest in json.load(sys.stdin).items():
 p=pathlib.Path(name);assert p.is_file() and not p.is_symlink() and hashlib.sha256(p.read_bytes()).hexdigest()==digest
""";
    static final String PRIVATE="""
import json,os,pathlib,stat,sys
q=json.load(sys.stdin);d=pathlib.Path(q['directory']);s=d.lstat()
assert d.is_absolute() and d.resolve()==d and stat.S_ISDIR(s.st_mode) and s.st_uid==os.getuid() and s.st_mode&0o077==0
""";
    static final String READ_ARTIFACTS="""
import json,os,pathlib,stat,sys
q=json.load(sys.stdin);d=pathlib.Path(q['directory'])
names=('before.json','agent-owner.json','owners.json','ready.json','run.json')
if not d.exists():
 print(json.dumps(dict.fromkeys(names)));sys.exit(0)
s=d.lstat();assert d.is_absolute() and d.resolve()==d and stat.S_ISDIR(s.st_mode) and s.st_uid==os.getuid() and s.st_mode&0o077==0
r={}
for name in names:
 p=d/name
 if not p.exists():r[name]=None;continue
 s=p.lstat();assert stat.S_ISREG(s.st_mode) and s.st_uid==os.getuid() and s.st_mode&0o077==0 and s.st_size<=16384
 r[name]=p.read_text()
print(json.dumps(r))
""";
    static final String STOP=PRIVATE+"""
p=d/'request-stop';fd=os.open(p,os.O_CREAT|os.O_EXCL|os.O_WRONLY|os.O_NOFOLLOW,0o600)
try:assert os.write(fd,b'STOP\\n')==5
finally:os.close(fd)
""";
    static final String WRITE_EXPORTS=PRIVATE+"""
import hashlib
assert set(q['files'])=={'backend-command.json','backend-result.json','backend-ack.json','journal-inspection.json'}
for name,value in q['files'].items():
 raw=value.encode();assert len(raw)<=16384
 p=d/name;fd=os.open(p,os.O_WRONLY|os.O_CREAT|os.O_EXCL|os.O_NOFOLLOW,0o600)
 try:
  with os.fdopen(fd,'wb') as f:f.write(raw);f.flush();os.fsync(f.fileno())
 except BaseException:raise
 assert hashlib.sha256(p.read_bytes()).digest()==hashlib.sha256(raw).digest()
""";
}
