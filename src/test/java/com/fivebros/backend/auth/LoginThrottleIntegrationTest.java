package com.fivebros.backend.auth;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.ResultActions;

import com.fivebros.backend.support.ApiIntegrationTest;

class LoginThrottleIntegrationTest extends ApiIntegrationTest {

    private static final String WRONG = "Wrong-Password-123";

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void fiveWrongPasswordsBlockEvenTheCorrectOneButNotOtherAccounts() throws Exception {
        fail(operator.getEmail(), LoginThrottle.MAX_FAILURES);

        assertBlocked(operator.getEmail(), PASSWORD);
        assertBlocked("OPERATOR@example.test", PASSWORD);
        attempt(admin.getEmail(), PASSWORD).andExpect(status().isOk());
    }

    @Test
    void failuresOlderThanTheWindowNoLongerCount() throws Exception {
        fail(operator.getEmail(), LoginThrottle.MAX_FAILURES);
        ageEvents("");
        fail(operator.getEmail(), LoginThrottle.MAX_FAILURES - 1);

        attempt(operator.getEmail(), PASSWORD).andExpect(status().isOk());
    }

    @Test
    void blockedAttemptsAreLoggedButNotCounted() throws Exception {
        fail(operator.getEmail(), LoginThrottle.MAX_FAILURES);
        for (int attempt = 0; attempt < LoginThrottle.MAX_FAILURES; attempt++) {
            assertBlocked(operator.getEmail(), WRONG);
        }
        ageEvents(" WHERE reason = 'BAD_CREDENTIALS'");

        attempt(operator.getEmail(), PASSWORD).andExpect(status().isOk());
    }

    @Test
    void aSuccessfulLoginResetsTheCount() throws Exception {
        fail(operator.getEmail(), LoginThrottle.MAX_FAILURES - 1);
        attempt(operator.getEmail(), PASSWORD).andExpect(status().isOk());
        fail(operator.getEmail(), LoginThrottle.MAX_FAILURES - 1);

        attempt(operator.getEmail(), PASSWORD).andExpect(status().isOk());
    }

    @Test
    void anAdminPasswordResetLiftsTheBlock() throws Exception {
        fail(operator.getEmail(), LoginThrottle.MAX_FAILURES);
        String password = "Another-Test-Password!";
        mvc.perform(put("/api/v1/users/" + operator.getId() + "/password")
                        .header("Authorization", bearer(login(admin)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(Map.of("password", password))))
                .andExpect(status().isOk());

        attempt(operator.getEmail(), password).andExpect(status().isOk());
    }

    @Test
    void unknownEmailsAreBlockedTheSameWaySoTheyCannotBeToldApart() throws Exception {
        fail("nobody@example.test", LoginThrottle.MAX_FAILURES);

        assertBlocked("nobody@example.test", WRONG);
    }

    private void fail(String email, int times) throws Exception {
        for (int attempt = 0; attempt < times; attempt++) {
            attempt(email, WRONG)
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
        }
    }

    private void assertBlocked(String email, String password) throws Exception {
        attempt(email, password)
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("TOO_MANY_LOGIN_ATTEMPTS"));
    }

    private ResultActions attempt(String email, String password) throws Exception {
        return mvc.perform(post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(Map.of("email", email, "password", password))));
    }

    /** Database chặn sửa nhật ký, nên tắt trigger trong lúc lùi giờ của dữ liệu test. */
    private void ageEvents(String where) {
        jdbc.execute("ALTER TABLE public.audit_events DISABLE TRIGGER audit_events_append_only");
        try {
            jdbc.update("UPDATE public.audit_events SET occurred_at = occurred_at - interval '16 minutes'" + where);
        } finally {
            jdbc.execute("ALTER TABLE public.audit_events ENABLE TRIGGER audit_events_append_only");
        }
    }
}
