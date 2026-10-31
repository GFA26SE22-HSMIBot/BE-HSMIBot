package com.hsmibot.media.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.Objects;
import java.util.Map;
import java.time.Duration;
import java.net.http.HttpClient;
import org.springframework.http.client.JdkClientHttpRequestFactory;

@Component
public class SupabaseMediaStorage {
    private final String baseUrl;
    private final String serviceRoleKey;
    private final String bucket;

    public SupabaseMediaStorage(
                                @Value("${app.supabase.url:}") String baseUrl,
                                @Value("${app.supabase.service-role-key:}") String serviceRoleKey,
                                @Value("${app.supabase.media-bucket:media}") String bucket) {
        this.baseUrl = trimBaseUrl(baseUrl);
        this.serviceRoleKey = serviceRoleKey;
        this.bucket = bucket;
    }

    public String upload(String objectKey, String contentType, byte[] bytes) {
        requireConfigured();
        String path = "/storage/v1/object/" + bucket + "/" + objectKey;
        client().post().uri(baseUrl + path)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + serviceRoleKey)
                .header("apikey", serviceRoleKey)
                .header("x-upsert", "true")
                .contentType(MediaType.parseMediaType(contentType))
                .body(bytes)
                .retrieve().toBodilessEntity();
        return baseUrl + path;
    }

    public Download download(String objectKey, String contentType) {
        requireConfigured();
        String path = "/storage/v1/object/" + bucket + "/" + objectKey;
        var response = client().get().uri(baseUrl + path)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + serviceRoleKey)
                .header("apikey", serviceRoleKey)
                .retrieve().toEntity(byte[].class);
        return new Download(Objects.requireNonNullElse(response.getBody(), new byte[0]),
                contentType == null ? MediaType.APPLICATION_OCTET_STREAM_VALUE : contentType);
    }
    public enum Deletion { DELETED, ALREADY_ABSENT }

    /**
     * Deletes one object through the Storage API. Returns only when Storage confirmed the deletion (2xx) or reported
     * the object as missing; every other answer throws, so the caller keeps its metadata and retries later.
     */
    public Deletion delete(String objectKey) {
        requireConfigured();
        String path = "/storage/v1/object/" + bucket + "/" + objectKey;
        try {
            client().delete().uri(baseUrl + path)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + serviceRoleKey)
                    .header("apikey", serviceRoleKey)
                    .retrieve().toBodilessEntity();
            return Deletion.DELETED;
        } catch (org.springframework.web.client.HttpClientErrorException.NotFound missing) {
            return Deletion.ALREADY_ABSENT;
        } catch (org.springframework.web.client.HttpClientErrorException.BadRequest e) {
            // Some Storage versions answer a missing object with 400 and {"statusCode":"404",...}.
            if (e.getResponseBodyAsString().replace(" ", "").contains("\"statusCode\":\"404\"")) return Deletion.ALREADY_ABSENT;
            throw e;
        }
    }

    public String signedUrl(String objectKey, int expiresInSeconds) {
        requireConfigured();
        String path = "/storage/v1/object/sign/" + bucket + "/" + objectKey;
        var response = client().post().uri(baseUrl + path)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + serviceRoleKey)
                .header("apikey", serviceRoleKey)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("expiresIn", expiresInSeconds))
                .retrieve().body(java.util.Map.class);
        Object value = response == null ? null : response.get("signedURL");
        if (value == null) throw new IllegalStateException("Supabase did not return a signed URL");
        String signed = value.toString(); return signed.startsWith("http") ? signed : baseUrl + signed;
    }

    private void requireConfigured() {
        if (baseUrl.isBlank() || serviceRoleKey.isBlank() || bucket.isBlank()) {
            throw new IllegalStateException("Supabase Storage is not configured.");
        }
    }
    private RestClient client() {
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(3)).build());
        factory.setReadTimeout(Duration.ofSeconds(8));
        return RestClient.builder().requestFactory(factory).build();
    }

    private static String trimBaseUrl(String value) {
        if (value == null) return "";
        return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
    }

    public record Download(byte[] bytes, String contentType) {}
}
