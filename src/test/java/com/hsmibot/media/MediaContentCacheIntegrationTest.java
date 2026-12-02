package com.hsmibot.media;

import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.assertj.core.api.Assertions.assertThat;

/** Verifies ETag/304 conditional caching and permission safety on GET /api/media/{id}/content. */
class MediaContentCacheIntegrationTest extends MediaRetentionIntegrationTest {

    @Test
    void contentReturnsEtagAndRevalidatesWith304WithoutLeakingStreamOrBypassingAuth() throws Exception {
        long id = capture();
        byte[] payload = mediaBytes.get(row(id).getObjectKey());

        HttpClient client = HttpClient.newHttpClient();
        URI contentUri = URI.create("http://localhost:" + serverPort + "/api/media/" + id + "/content");

        HttpResponse<byte[]> initial = client.send(
                HttpRequest.newBuilder(contentUri)
                        .header("Authorization", "Bearer " + accessToken(owner))
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofByteArray());

        assertThat(initial.statusCode()).isEqualTo(200);
        assertThat(initial.body()).containsExactly(payload);
        String etag = initial.headers().firstValue("ETag").orElse("");
        String cacheControl = initial.headers().firstValue("Cache-Control").orElse("");
        assertThat(etag).startsWith("\"media-" + id + "-");
        assertThat(cacheControl).contains("private").contains("no-cache").doesNotContain("no-store");

        HttpResponse<byte[]> revalidated = client.send(
                HttpRequest.newBuilder(contentUri)
                        .header("Authorization", "Bearer " + accessToken(owner))
                        .header("If-None-Match", etag)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofByteArray());

        assertThat(revalidated.statusCode()).isEqualTo(304);
        assertThat(revalidated.body()).isEmpty();
        assertThat(revalidated.headers().firstValue("ETag")).hasValue(etag);
        assertThat(revalidated.headers().firstValue("Cache-Control").orElse("")).contains("private").contains("no-cache");

        // Range requests must keep serving 206 Partial Content rather than 304.
        HttpResponse<byte[]> ranged = client.send(
                HttpRequest.newBuilder(contentUri)
                        .header("Authorization", "Bearer " + accessToken(owner))
                        .header("If-None-Match", etag)
                        .header("Range", "bytes=0-15")
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofByteArray());

        assertThat(ranged.statusCode()).isEqualTo(206);
        assertThat(ranged.body()).hasSize(16);

        // Unauthorized MEMBER must receive 403 even with matching ETag.
        HttpResponse<byte[]> forbidden = client.send(
                HttpRequest.newBuilder(contentUri)
                        .header("Authorization", "Bearer " + accessToken(memberAccount))
                        .header("If-None-Match", etag)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofByteArray());

        assertThat(forbidden.statusCode()).isEqualTo(403);

        // Stream guard must have closed cleanly on 304 so delete does not hit MEDIA_STREAM_IN_USE.
        mediaService.delete(owner, id);

        HttpResponse<byte[]> afterDelete = client.send(
                HttpRequest.newBuilder(contentUri)
                        .header("Authorization", "Bearer " + accessToken(owner))
                        .header("If-None-Match", etag)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofByteArray());

        assertThat(afterDelete.statusCode()).isEqualTo(404);
    }
}
