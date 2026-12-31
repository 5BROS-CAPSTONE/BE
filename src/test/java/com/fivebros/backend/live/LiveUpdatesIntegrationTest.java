package com.fivebros.backend.live;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;

import com.fivebros.backend.account.UserAccount;
import com.fivebros.backend.security.Role;
import com.fivebros.backend.support.ApiIntegrationTest;

/** Chạy trên cổng thật, vì đường nối giữ mở không thử được đầy đủ bằng MockMvc. */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.config.import=",
            "spring.jpa.properties.hibernate.session_factory.statement_inspector="
                    + "com.fivebros.backend.support.AuditCoverage$Inspector"
        })
class LiveUpdatesIntegrationTest extends ApiIntegrationTest {

    /** Cổng thật tạo bộ lọc nhật ký của test rất sớm, nên phải dựng EntityManagerFactory trước nó. */
    @TestConfiguration(proxyBeanMethods = false)
    static class DatabaseFirst {
        @Bean
        static BeanFactoryPostProcessor auditFilterNeedsDatabase() {
            return factory -> factory.getBeanDefinition("auditCoverageFilter").setDependsOn("entityManagerFactory");
        }
    }

    @Value("${local.server.port}")
    int port;

    @Autowired
    JdbcTemplate db;

    @Autowired
    LiveUpdates updates;

    private final HttpClient http = HttpClient.newHttpClient();

    @AfterEach
    void cleanTickets() {
        clearAuditEvents();
        for (String table :
                new String[] {"ticket_messages", "ticket_events", "internal_notifications", "customer_notifications"}) {
            db.update("DELETE FROM public." + table);
        }
        db.update("DELETE FROM public.tickets");
    }

    @Test
    void ticketChangesReachOnlyPeopleWhoMaySeeTheTicket() throws Exception {
        UserAccount owner = user("owner@live.test", Role.CUSTOMER);
        UserAccount stranger = user("stranger@live.test", Role.CUSTOMER);
        UserAccount manager = user("manager@live.test", Role.MANAGER);
        String ownerToken = login(owner);
        try (Stream mine = listen(ownerToken);
                Stream other = listen(login(stranger));
                Stream staff = listen(login(manager))) {
            // Bản nháp chỉ người tạo biết.
            String response = post(ownerToken, "/api/v1/tickets", Map.of("kind", "MISSION_REQUEST", "title", "Nháp"));
            assertThat(mine.next()).isEqualTo("tickets");
            assertThat(staff.quiet()).isTrue();

            UUID ticket = UUID.fromString(read(response).get("id").asString());
            db.update("UPDATE public.tickets SET status = 'SUBMITTED', submitted_at = now() WHERE id = ?", ticket);
            post(
                    login(manager),
                    "/api/v1/tickets/" + ticket + "/actions",
                    Map.of(
                            "action",
                            "START_REVIEW",
                            "version",
                            read(response).get("version").asLong()));
            assertThat(mine.next()).isEqualTo("tickets");
            assertThat(staff.next()).isEqualTo("tickets");
            assertThat(other.quiet()).isTrue();
        }
    }

    @Test
    void needsALoginAndEndsCleanly() throws Exception {
        assertThat(http.send(request(null), HttpResponse.BodyHandlers.ofString())
                        .statusCode())
                .isEqualTo(401);
        try (Stream stream = listen(login(admin))) {
            assertThat(updates.openStreams(admin.getId())).isEqualTo(1);
        }
        try (Stream stream = listen(login(operator))) {
            updates.close();
            assertThat(updates.openStreams(operator.getId())).isZero();
        }
        assertThat(db.queryForObject(
                        "SELECT count(*) FROM public.audit_events WHERE action_code = 'ACCESS_DENIED'", Integer.class))
                .isZero();
    }

    private UserAccount user(String email, Role role) {
        return users.saveAndFlush(
                new UserAccount(email, "Live user", admin.getPasswordHash(), Set.of(role), clock.instant()));
    }

    private HttpRequest request(String token) {
        var builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/me/events"));
        if (token != null) builder.header("Authorization", bearer(token));
        return builder.build();
    }

    private Stream listen(String token) throws Exception {
        var response = http.send(request(token), HttpResponse.BodyHandlers.ofInputStream());
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("Content-Type").orElseThrow()).startsWith("text/event-stream");
        Stream stream = new Stream(response.body());
        assertThat(stream.next()).isEqualTo("ready");
        return stream;
    }

    private String post(String token, String path, Object body) throws Exception {
        var response = http.send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                        .header("Authorization", bearer(token))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body(body)))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as(response.body()).isBetween(200, 299);
        return response.body();
    }

    /** Đọc tên các sự kiện ở luồng riêng để test chờ được có giới hạn. */
    private static final class Stream implements AutoCloseable {
        private final BlockingQueue<String> names = new LinkedBlockingQueue<>();
        private final InputStream body;

        Stream(InputStream body) {
            this.body = body;
            Thread.ofVirtual().start(() -> {
                try (var reader = new BufferedReader(new InputStreamReader(body, StandardCharsets.UTF_8))) {
                    for (String line = reader.readLine(); line != null; line = reader.readLine()) {
                        if (line.startsWith("event:"))
                            names.add(line.substring(6).strip());
                    }
                } catch (IOException ignored) {
                    // Test đã đóng đường nối.
                }
            });
        }

        String next() throws InterruptedException {
            return names.poll(15, TimeUnit.SECONDS);
        }

        boolean quiet() throws InterruptedException {
            return names.poll(3, TimeUnit.SECONDS) == null;
        }

        @Override
        public void close() throws IOException {
            body.close();
        }
    }
}
