package com.fivebros.backend.ticket;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

/** Chạy với một server giả trên máy, không gọi tới Supabase thật. */
class SupabaseAttachmentStorageTest {
    private static final String PATH = "/storage/v1/object/tickets/";
    private final Map<String, byte[]> files = new ConcurrentHashMap<>();
    private HttpServer server;
    private String url;
    private volatile String apiKey;
    private volatile String authorization;
    private volatile String contentType;
    private volatile boolean broken;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", this::answer);
        server.start();
        url = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void savesLoadsAndDeletesAFileInThePrivateBucket() throws IOException {
        var storage = new SupabaseAttachmentStorage(url, "sb_secret_example", "tickets");
        byte[] content = {1, 2, 3};
        storage.save("a.pdf", content, MediaType.APPLICATION_PDF);
        assertThat(files).containsOnlyKeys(PATH + "a.pdf");
        assertThat(contentType).isEqualTo("application/pdf");
        assertThat(apiKey).isEqualTo("sb_secret_example");
        assertThat(authorization).isNull();
        assertThat(storage.load("a.pdf").getContentAsByteArray()).isEqualTo(content);
        assertThatThrownBy(() -> storage.save("a.pdf", content, MediaType.APPLICATION_PDF))
                .isInstanceOf(IOException.class);
        storage.delete("a.pdf");
        assertThat(storage.load("a.pdf")).isNull();
        storage.delete("a.pdf");
    }

    @Test
    void legacyKeysAlsoGoInTheAuthorizationHeader() throws IOException {
        new SupabaseAttachmentStorage(url, "eyJexample", "tickets").save("a.png", new byte[] {1}, MediaType.IMAGE_PNG);
        assertThat(apiKey).isEqualTo("eyJexample");
        assertThat(authorization).isEqualTo("Bearer eyJexample");
    }

    @Test
    void aBrokenStorageOrAWrongBucketIsAnErrorNotAMissingFile() {
        assertThatThrownBy(() -> new SupabaseAttachmentStorage(url, "key", "other").load("a.pdf"))
                .isInstanceOf(IOException.class);
        broken = true;
        var storage = new SupabaseAttachmentStorage(url, "key", "tickets");
        assertThatThrownBy(() -> storage.load("a.pdf")).isInstanceOf(IOException.class);
        assertThatThrownBy(() -> storage.delete("a.pdf")).isInstanceOf(IOException.class);
    }

    @Test
    void halfConfiguredStorageStopsTheApplication() {
        assertThatThrownBy(() -> new AttachmentStorageConfiguration().attachmentStorage(url, "", "tickets", ""))
                .isInstanceOf(IllegalStateException.class);
    }

    private void answer(HttpExchange exchange) throws IOException {
        apiKey = exchange.getRequestHeaders().getFirst("apikey");
        authorization = exchange.getRequestHeaders().getFirst("Authorization");
        contentType = exchange.getRequestHeaders().getFirst("Content-Type");
        String path = exchange.getRequestURI().getPath();
        byte[] sent = exchange.getRequestBody().readAllBytes();
        if (broken) {
            reply(exchange, 500, "{}".getBytes());
        } else if (!path.startsWith(PATH)) {
            error(exchange, "Bucket not found");
        } else if ("POST".equals(exchange.getRequestMethod())) {
            boolean added = files.putIfAbsent(path, sent) == null;
            reply(exchange, added ? 200 : 400, "{}".getBytes());
        } else {
            byte[] found = "DELETE".equals(exchange.getRequestMethod()) ? files.remove(path) : files.get(path);
            if (found == null) error(exchange, "Object not found");
            else reply(exchange, 200, found);
        }
    }

    private static void error(HttpExchange exchange, String message) throws IOException {
        reply(
                exchange,
                400,
                ("{\"statusCode\":\"404\",\"error\":\"not_found\",\"message\":\"" + message + "\"}").getBytes());
    }

    private static void reply(HttpExchange exchange, int status, byte[] body) throws IOException {
        exchange.sendResponseHeaders(status, body.length);
        exchange.getResponseBody().write(body);
        exchange.close();
    }
}
