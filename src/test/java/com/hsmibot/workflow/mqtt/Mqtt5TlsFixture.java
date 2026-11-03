package com.hsmibot.workflow.mqtt;

import javax.net.ssl.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.KeyStore;
import java.util.*;
import java.util.concurrent.*;

/** Isolated loopback MQTT 5 wire fixture, not a production broker. No staging/network dependencies.
 * Implements CONNECT, SUBSCRIBE, QoS1 PUBLISH/PUBACK and PING needed to exercise the real Paho adapter.
 */
final class Mqtt5TlsFixture implements AutoCloseable {
    record Packet(int header,byte[] body) {}
    record Published(String topic,String payload) {}
    private final SSLServerSocket listener;
    private final ExecutorService workers=Executors.newVirtualThreadPerTaskExecutor();
    private final SSLContext tls;
    private volatile Socket connection;
    private volatile OutputStream output;
    private volatile boolean closed;
    private int messageId=100;
    final java.util.List<String> trace=new java.util.concurrent.CopyOnWriteArrayList<>();
    final BlockingQueue<Published> published=new LinkedBlockingQueue<>();
    /** SUBACK reason code for every requested topic: 1 grants QoS 1, 0x87 is "Not authorized". */
    volatile int subackReasonCode=1;
    /** When set, the SUBACK is held until the test counts this down. */
    volatile CountDownLatch subackGate;

    Mqtt5TlsFixture(Path directory) throws Exception {
        Path store=directory.resolve("fixture.p12");
        var process=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","keytool").toString(),
                "-genkeypair","-alias","test","-keyalg","RSA","-storetype","PKCS12","-keystore",store.toString(),
                "-storepass","test-only-password","-keypass","test-only-password","-dname","CN=localhost",
                "-ext","SAN=dns:localhost","-validity","2","-noprompt").redirectErrorStream(true).start();
        if (process.waitFor()!=0) throw new IOException("Cannot generate test TLS certificate");
        var keys=KeyStore.getInstance("PKCS12");
        try(var in=Files.newInputStream(store)){keys.load(in,"test-only-password".toCharArray());}
        var km=KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()); km.init(keys,"test-only-password".toCharArray());
        var trust=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()); trust.init(keys);
        tls=SSLContext.getInstance("TLS"); tls.init(km.getKeyManagers(),trust.getTrustManagers(),null);
        listener=(SSLServerSocket)tls.getServerSocketFactory().createServerSocket(0,10,InetAddress.getLoopbackAddress());
        workers.submit(()->{while(!closed){try{var socket=listener.accept();trace.add("accept");connection=socket;output=socket.getOutputStream();workers.submit(()->serve(socket));}catch(IOException e){if(!closed)throw new UncheckedIOException(e);}}});
    }
    String uri(){return "ssl://localhost:"+listener.getLocalPort();}
    SSLSocketFactory clientSockets(){return tls.getSocketFactory();}
    void disconnect() throws IOException { connection.close(); }
    synchronized void deliver(String topic,String payload) throws IOException {
        var b=new ByteArrayOutputStream(); var d=new DataOutputStream(b); d.writeUTF(topic); d.writeShort(++messageId);
        d.writeByte(0);d.write(payload.getBytes(StandardCharsets.UTF_8));send(0x32,b.toByteArray());
    }
    private void serve(Socket socket) {
        try(var input=socket.getInputStream()){
            while(!closed&&!socket.isClosed()){
                Packet p=read(input); int kind=p.header()>>4;trace.add("packet "+kind);
                if(kind==1)send(0x20,new byte[]{0,0,0}); // successful MQTT 5 CONNACK
                else if(kind==8){
                    var in=new DataInputStream(new ByteArrayInputStream(p.body()));int id=in.readUnsignedShort();skipProperties(in);
                    var ack=new ByteArrayOutputStream();var out=new DataOutputStream(ack);out.writeShort(id);out.writeByte(0);
                    while(in.available()>0){in.readUTF();in.readUnsignedByte();out.writeByte(subackReasonCode);}
                    trace.add("subscribe");var gate=subackGate;if(gate!=null&&!gate.await(10,TimeUnit.SECONDS))throw new IOException("SUBACK gate timeout");
                    send(0x90,ack.toByteArray());trace.add("suback");
                }else if(kind==3){
                    var in=new DataInputStream(new ByteArrayInputStream(p.body()));String topic=in.readUTF();int id=in.readUnsignedShort();skipProperties(in);
                    published.put(new Published(topic,new String(in.readAllBytes(),StandardCharsets.UTF_8)));
                    send(0x40,new byte[]{(byte)(id>>8),(byte)id});
                }else if(kind==12)send(0xd0,new byte[0]);
                else if(kind==14)break;
            }
        }catch(Exception e){trace.add("error "+e);if(!closed && !(e instanceof EOFException) && !(e instanceof java.net.SocketException))throw new RuntimeException(e);}
    }
    private static void skipProperties(InputStream input) throws IOException {int n=variable(input);input.readNBytes(n);}
    private static int variable(InputStream in) throws IOException {
        int value=0,multiplier=1,b;
        do{b=in.read();if(b<0)throw new EOFException();value+=(b&127)*multiplier;multiplier*=128;}while((b&128)!=0);
        return value;
    }
    private static Packet read(InputStream in) throws IOException {
        int h=in.read();if(h<0)throw new EOFException();return new Packet(h,in.readNBytes(variable(in)));
    }
    private synchronized void send(int header,byte[] body) throws IOException {
        output.write(header);int n=body.length;
        do{int b=n%128;n/=128;output.write(n>0?b|128:b);}while(n>0);output.write(body);output.flush();
    }
    @Override public void close() throws Exception {closed=true;if(connection!=null)connection.close();listener.close();workers.shutdownNow();}
}
