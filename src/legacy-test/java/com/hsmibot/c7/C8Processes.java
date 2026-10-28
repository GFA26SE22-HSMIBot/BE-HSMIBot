package com.hsmibot.c7;

import java.io.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;
import static com.hsmibot.c7.C7Support.*;

/** Real bounded OS processes. Tests inject Exec and never invoke this implementation. */
final class C8Processes {
    interface Child {
        boolean alive();
        byte[] output();
        int await(Duration bound);
        void closeClient();
    }
    interface Exec {
        Child start(List<String> argv,byte[] input);
        default C8BoundedLauncher.Reply call(List<String> argv,byte[] input,Duration bound) {
            var child=start(argv,input);
            try {int exit=child.await(bound);return new C8BoundedLauncher.Reply(exit,new String(child.output(),java.nio.charset.StandardCharsets.UTF_8));}
            finally {if(child.alive())child.closeClient();}
        }
    }
    static final class Real implements Exec {
        public Child start(List<String> argv,byte[] input) {
            try {
                var builder=new ProcessBuilder(argv);var env=builder.environment();env.keySet().removeIf(k->!Set.of("PATH","HOME","LANG","SSH_AUTH_SOCK").contains(k));
                var process=builder.start();var out=new Bounded(process.getInputStream());var err=new Bounded(process.getErrorStream());out.start();err.start();
                require(input.length<=131072,"C8_PROCESS_INPUT_LIMIT");
                Thread writer=new Thread(()->{try(var stream=process.getOutputStream()){stream.write(input);}catch(IOException ignored){}},"c8-bounded-input");writer.setDaemon(true);writer.start();
                return new Child(){
                    public boolean alive(){return process.isAlive();}
                    public byte[] output(){require(!out.failed&&!err.failed,"C8_PROCESS_OUTPUT_UNVERIFIED");return out.bytes();}
                    public int await(Duration bound) {
                        try {
                            require(process.waitFor(bound.toMillis(),TimeUnit.MILLISECONDS),"C8_PROCESS_TIMEOUT");
                            out.join(100);err.join(100);require(!out.isAlive()&&!err.isAlive(),"C8_PROCESS_OUTPUT_UNVERIFIED");output();return process.exitValue();
                        }catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException("C8_INTERRUPTED");}
                    }
                    public void closeClient(){process.destroy();try{if(!process.waitFor(200,TimeUnit.MILLISECONDS))process.destroyForcibly();}catch(InterruptedException e){Thread.currentThread().interrupt();}}
                };
            }catch(IOException e){throw new IllegalStateException("C8_PROCESS_START_FAILED");}
        }
    }
    private static final class Bounded extends Thread {
        final InputStream input;final ByteArrayOutputStream buffer=new ByteArrayOutputStream();volatile boolean failed;
        Bounded(InputStream input){super("c8-bounded-output");this.input=input;setDaemon(true);}
        public void run(){try(input){byte[] chunk=new byte[4096];int n;while((n=input.read(chunk))!=-1){synchronized(buffer){if(buffer.size()+n>1048576){failed=true;return;}buffer.write(chunk,0,n);}}}catch(IOException e){failed=true;}}
        byte[] bytes(){synchronized(buffer){return buffer.toByteArray();}}
    }
}
