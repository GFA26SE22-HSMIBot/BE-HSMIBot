package com.hsmibot.face.recognition;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import static org.assertj.core.api.Assertions.*;

/** Real HTTP transport: exact path/auth/JSON consumed by the Pi enrollment API. */
class FaceAiHttpClientTest {
    final JsonMapper json=new JsonMapper();

    @Test void fiveNormalizedImagesAndTokenReachTheEnrollmentRoute() throws Exception {
        var observed=new AtomicReference<Map<String,Object>>();
        var upgrade=new AtomicReference<String>("not-observed");
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        float[] vector=new float[512];vector[0]=1;
        String encoded=Base64.getEncoder().encodeToString(FaceAiClient.encode(vector));
        byte[] response=json.writeValueAsBytes(Map.of("ok",true,"model",Map.of("fingerprint","a".repeat(64)),
            "embeddings",List.of(encoded,encoded,encoded,encoded,encoded)));
        server.createContext("/v1/faces/enroll",exchange->{
            upgrade.set(exchange.getRequestHeaders().getFirst("Upgrade"));
            observed.set(Map.of("method",exchange.getRequestMethod(),"authorization",exchange.getRequestHeaders().getFirst("Authorization"),
                "type",exchange.getRequestHeaders().getFirst("Content-Type"),"body",exchange.getRequestBody().readAllBytes()));
            exchange.getResponseHeaders().set("Content-Type","application/json");
            exchange.sendResponseHeaders(200,response.length);
            try(var output=exchange.getResponseBody()){output.write(response);}
        });
        server.start();
        try {
            var client=new FaceAiClient("http://127.0.0.1:"+server.getAddress().getPort(),"fixture-token",1000,1000,json);
            var images=List.of(new byte[]{1},new byte[]{2},new byte[]{3},new byte[]{4},new byte[]{5});
            var result=client.enroll(images);
            assertThat(result.fingerprint()).isEqualTo("a".repeat(64));assertThat(result.embeddings()).hasSize(5);
            assertThat(observed.get()).containsEntry("method","POST").containsEntry("authorization","Bearer fixture-token")
                .containsEntry("type","application/json");
            // uvicorn rejects an h2c upgrade on a request with a body.
            assertThat(upgrade.get()).isNull();
            var payload=json.readTree((byte[])observed.get().get("body")).path("images");
            assertThat(payload.size()).isEqualTo(5);
            for(int index=0;index<5;index++)assertThat(Base64.getDecoder().decode(payload.get(index).asText())).isEqualTo(images.get(index));
        } finally {server.stop(0);}
    }

    @Test void visitorEnrollmentSendsThreePhotosAndGetsThreeVectors() throws Exception {
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        var observed=new AtomicReference<byte[]>();
        float[] vector=new float[512];vector[0]=1;
        String encoded=Base64.getEncoder().encodeToString(FaceAiClient.encode(vector));
        byte[] response=json.writeValueAsBytes(Map.of("ok",true,"model",Map.of("fingerprint","a".repeat(64)),
                "embeddings",List.of(encoded,encoded,encoded)));
        server.createContext("/v1/faces/enroll",exchange->{
            observed.set(exchange.getRequestBody().readAllBytes());
            exchange.getResponseHeaders().set("Content-Type","application/json");
            exchange.sendResponseHeaders(200,response.length);
            try(var output=exchange.getResponseBody()){output.write(response);}
        });
        server.start();
        try {
            var client=new FaceAiClient("http://127.0.0.1:"+server.getAddress().getPort(),"fixture-token",1000,1000,json);
            var result=client.enroll(List.of(new byte[]{1}, new byte[]{2}, new byte[]{3}));
            assertThat(result.embeddings()).hasSize(3);
            assertThat(json.readTree(observed.get()).path("images").size()).isEqualTo(3);
        } finally {server.stop(0);}
    }

    @Test void onlyThreeOrFivePhotosAreSentToTheAi() {
        var client=new FaceAiClient("http://127.0.0.1:9","fixture-token",1000,1000,json);
        for(int count:new int[]{0,1,2,4,6})
            assertThatThrownBy(()->client.enroll(Collections.nCopies(count,new byte[]{1})))
                .isInstanceOf(FaceAiClient.RejectedException.class)
                .satisfies(error->assertThat(((FaceAiClient.RejectedException)error).code()).isEqualTo("FACE_ENROLLMENT_COUNT"));
    }

    @Test void nullEmbeddingsAreAcceptedAsNoFaceSlots() throws Exception {
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        float[] vector=new float[512];vector[0]=1;
        String encoded=Base64.getEncoder().encodeToString(FaceAiClient.encode(vector));
        // Mix READY and NO_FACE (null / empty) slots — never seeded fake vectors.
        byte[] response=("{\"ok\":true,\"model\":{\"fingerprint\":\""+"a".repeat(64)
            +"\"},\"embeddings\":[\""+encoded+"\",null,\""+encoded+"\",\"\",\""+encoded+"\"]}").getBytes(StandardCharsets.UTF_8);
        server.createContext("/v1/faces/enroll",exchange->{
            exchange.getRequestBody().readAllBytes();
            exchange.getResponseHeaders().set("Content-Type","application/json");
            exchange.sendResponseHeaders(200,response.length);
            try(var output=exchange.getResponseBody()){output.write(response);}
        });
        server.start();
        try {
            var client=new FaceAiClient("http://127.0.0.1:"+server.getAddress().getPort(),"fixture-token",1000,1000,json);
            var result=client.enroll(Collections.nCopies(5,new byte[]{1}));
            assertThat(result.embeddings()).hasSize(5);
            assertThat(result.embeddings().get(0)).isNotNull();
            assertThat(result.embeddings().get(1)).isNull();
            assertThat(result.embeddings().get(3)).isNull();
        } finally {server.stop(0);}
    }

    @Test void modelFingerprintComesFromTheLoadedModelWithoutAnInference() throws Exception {
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        var loaded=new java.util.concurrent.atomic.AtomicBoolean(true);
        var authorization=new AtomicReference<String>();
        server.createContext("/internal/v1/models",exchange->{
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            byte[] response=("{\"models\":[{\"name\":\"antelopev2\",\"fingerprint\":\""+"b".repeat(64)+"\",\"loaded\":"+loaded.get()+"}]}")
                .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type","application/json");
            exchange.sendResponseHeaders(200,response.length);
            try(var output=exchange.getResponseBody()){output.write(response);}
        });
        server.start();
        try {
            var client=new FaceAiClient("http://127.0.0.1:"+server.getAddress().getPort(),"fixture-token",1000,1000,json);
            assertThat(client.modelFingerprint()).isEqualTo("b".repeat(64));
            assertThat(authorization.get()).isEqualTo("Bearer fixture-token");
            loaded.set(false);
            assertThatThrownBy(client::modelFingerprint).isInstanceOf(FaceAiClient.UnavailableException.class);
        } finally {server.stop(0);}
    }

    @Test void rejectionAndOutageRemainDistinctOverHttp() throws Exception {
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        var status=new java.util.concurrent.atomic.AtomicInteger(400);
        server.createContext("/v1/faces/enroll",exchange->{
            exchange.getRequestBody().readAllBytes();
            byte[] response="{\"ok\":false,\"slot\":3,\"code\":\"FACE_BLURRY\",\"message\":\"Ảnh 3: Ảnh chưa đủ rõ nét.\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type","application/json");
            exchange.sendResponseHeaders(status.get(),response.length);
            try(var output=exchange.getResponseBody()){output.write(response);}
        });
        server.start();
        try {
            var client=new FaceAiClient("http://127.0.0.1:"+server.getAddress().getPort(),"fixture-token",1000,1000,json);
            var images=Collections.nCopies(5,new byte[]{1});
            assertThatThrownBy(()->client.enroll(images)).isInstanceOf(FaceAiClient.RejectedException.class)
                .satisfies(error->{var rejected=(FaceAiClient.RejectedException)error;assertThat(rejected.code()).isEqualTo("FACE_BLURRY");assertThat(rejected.slot()).isEqualTo(3);});
            status.set(503);
            assertThatThrownBy(()->client.enroll(images)).isInstanceOf(FaceAiClient.UnavailableException.class);
        } finally {server.stop(0);}
    }
}
