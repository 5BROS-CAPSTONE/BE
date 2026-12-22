package com.fivebros.backend.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;

import com.fivebros.backend.support.ApiIntegrationTest;

class RefreshTokenIntegrationTest extends ApiIntegrationTest {

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void refreshReturnsAWorkingAccessTokenWithoutMovingTheSessionDeadline() throws Exception {
        JsonNode login = signIn();

        JsonNode renewed = read(refresh(login.get("refreshToken").asString())
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString());

        assertThat(renewed.get("refreshToken").asString())
                .isNotEqualTo(login.get("refreshToken").asString());
        assertThat(instant(renewed, "refreshExpiresAt")).isCloseTo(instant(login, "refreshExpiresAt"), second());
        assertThat(Duration.between(clock.instant(), instant(login, "refreshExpiresAt")))
                .isBetween(Duration.ofHours(11), Duration.ofHours(12));
        assertThat(renewed.get("user").get("email").asString()).isEqualTo(operator.getEmail());
        me(renewed.get("accessToken").asString()).andExpect(status().isOk());
        assertThat(sessions.count()).isEqualTo(1);
    }

    @Test
    void sessionWithAnExpiredAccessTokenCanStillBeRefreshed() throws Exception {
        JsonNode login = signIn();
        jdbc.update("UPDATE public.auth_sessions SET created_at = now() - interval '2 hours',"
                + " expires_at = now() - interval '1 hour'");
        me(login.get("accessToken").asString()).andExpect(status().isUnauthorized());

        JsonNode renewed = read(refresh(login.get("refreshToken").asString())
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString());

        me(renewed.get("accessToken").asString()).andExpect(status().isOk());
    }

    @Test
    void accessTokenNeverOutlivesTheSessionDeadline() throws Exception {
        JsonNode login = signIn();
        jdbc.update("UPDATE public.auth_sessions SET refresh_expires_at = now() + interval '5 minutes'");

        JsonNode renewed = read(refresh(login.get("refreshToken").asString())
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString());

        assertThat(instant(renewed, "expiresAt")).isEqualTo(instant(renewed, "refreshExpiresAt"));
        assertThat(renewed.get("expiresIn").asLong()).isBetween(1L, 300L);
    }

    @Test
    void refreshTokenWorksOnlyOnce() throws Exception {
        String token = signIn().get("refreshToken").asString();
        refresh(token).andExpect(status().isOk());

        assertRejected(token);
    }

    @Test
    void unknownExpiredAndRevokedRefreshTokensAreRejected() throws Exception {
        assertRejected("khong-ton-tai");

        String expired = signIn().get("refreshToken").asString();
        jdbc.update("UPDATE public.auth_sessions SET created_at = now() - interval '13 hours',"
                + " refresh_expires_at = now() - interval '1 hour'");
        assertRejected(expired);

        JsonNode loggedOut = signIn();
        mvc.perform(post("/api/v1/auth/logout")
                        .header(
                                "Authorization",
                                bearer(loggedOut.get("accessToken").asString())))
                .andExpect(status().isNoContent());
        assertRejected(loggedOut.get("refreshToken").asString());
    }

    @Test
    void lockingTheAccountEndsTheSessionForRefreshToo() throws Exception {
        String token = signIn().get("refreshToken").asString();
        mvc.perform(put("/api/v1/users/" + operator.getId())
                        .header("Authorization", bearer(login(admin)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(
                                Map.of("email", operator.getEmail(), "fullName", "Operator", "status", "DISABLED"))))
                .andExpect(status().isOk());

        assertRejected(token);
    }

    @Test
    void blankRefreshTokenIsABadRequestAndOnlyTheHashIsStored() throws Exception {
        refresh(" ").andExpect(status().isBadRequest());

        String token = signIn().get("refreshToken").asString();
        assertThat(jdbc.queryForObject("SELECT refresh_token_hash FROM public.auth_sessions", String.class))
                .hasSize(64)
                .isNotEqualTo(token);
    }

    private JsonNode signIn() throws Exception {
        return read(mvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(Map.of("email", operator.getEmail(), "password", PASSWORD))))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString());
    }

    private ResultActions refresh(String token) throws Exception {
        return mvc.perform(post("/api/v1/auth/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(Map.of("refreshToken", token))));
    }

    private void assertRejected(String token) throws Exception {
        refresh(token)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("REFRESH_TOKEN_INVALID"));
    }

    private ResultActions me(String token) throws Exception {
        return mvc.perform(get("/api/v1/auth/me").header("Authorization", bearer(token)));
    }

    private static Instant instant(JsonNode node, String field) {
        return Instant.parse(node.get(field).asString());
    }

    private static org.assertj.core.data.TemporalUnitOffset second() {
        return org.assertj.core.api.Assertions.within(1, ChronoUnit.SECONDS);
    }
}
