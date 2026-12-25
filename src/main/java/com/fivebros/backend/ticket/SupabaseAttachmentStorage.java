package com.fivebros.backend.ticket;

import java.io.IOException;
import java.net.http.HttpClient;
import java.time.Duration;

import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/** Lưu vào một bucket riêng tư của Supabase Storage. Client không bao giờ thấy khoá hay link của file. */
class SupabaseAttachmentStorage implements AttachmentStorage {
    private static final String OBJECT = "/storage/v1/object/{bucket}/{key}";

    private final RestClient http;
    private final String bucket;

    SupabaseAttachmentStorage(String projectUrl, String secretKey, String bucket) {
        var requests = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(5))
                .build());
        requests.setReadTimeout(Duration.ofSeconds(30));
        RestClient.Builder client = RestClient.builder()
                .requestFactory(requests)
                .baseUrl(projectUrl.strip().replaceAll("/+$", ""))
                .defaultHeader("apikey", secretKey.strip());
        // Khoá service_role kiểu cũ là JWT và cần thêm Authorization; khoá sb_secret_ mới thì không được gửi ở đó.
        if (secretKey.strip().startsWith("eyJ")) {
            client.defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + secretKey.strip());
        }
        this.http = client.build();
        this.bucket = bucket.strip();
    }

    @Override
    public void save(String key, byte[] content, MediaType type) throws IOException {
        try {
            http.post()
                    .uri(OBJECT, bucket, key)
                    .header("x-upsert", "false")
                    .contentType(type)
                    .body(content)
                    .retrieve()
                    .toBodilessEntity();
        } catch (RestClientException e) {
            throw failed("save", e);
        }
    }

    @Override
    public Resource load(String key) throws IOException {
        try {
            byte[] content = http.get().uri(OBJECT, bucket, key).retrieve().body(byte[].class);
            return new ByteArrayResource(content == null ? new byte[0] : content);
        } catch (RestClientResponseException e) {
            if (missing(e)) return null;
            throw failed("load", e);
        } catch (RestClientException e) {
            throw failed("load", e);
        }
    }

    @Override
    public void delete(String key) throws IOException {
        try {
            http.delete().uri(OBJECT, bucket, key).retrieve().toBodilessEntity();
        } catch (RestClientResponseException e) {
            if (!missing(e)) throw failed("delete", e);
        } catch (RestClientException e) {
            throw failed("delete", e);
        }
    }

    /** Supabase trả HTTP 400 kèm "statusCode":"404" khi không có file; sai tên bucket thì vẫn là lỗi cấu hình. */
    private static boolean missing(RestClientResponseException e) {
        String body = e.getResponseBodyAsString();
        return !body.contains("Bucket not found")
                && (e.getStatusCode().value() == 404 || body.contains("\"statusCode\":\"404\""));
    }

    private static IOException failed(String action, RestClientException e) {
        return new IOException("Supabase Storage could not " + action + " the file", e);
    }
}
