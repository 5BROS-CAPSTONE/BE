package com.fivebros.backend.settings;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.ResultMatcher;
import tools.jackson.databind.JsonNode;

import com.fivebros.backend.account.UserAccount;
import com.fivebros.backend.security.Role;
import com.fivebros.backend.support.ApiIntegrationTest;

class SystemSettingsIntegrationTest extends ApiIntegrationTest {

    private static final String PATH = "/api/v1/system-settings";

    @Autowired
    JdbcTemplate jdbc;

    /** Các test khác dùng chung database nên phải trả về giá trị ban đầu. */
    @AfterEach
    void restoreDefaults() {
        jdbc.update("""
                UPDATE public.system_settings SET organization_name = 'HTX Nông Nghiệp Tháp Mười',
                    contact_phone = NULL, contact_email = NULL, session_hours = 12, login_max_failures = 5,
                    login_block_minutes = 15, activation_link_hours = 72, pdf_max_mb = 20,
                    maintenance_enabled = FALSE, maintenance_message = NULL, updated_by = NULL
                """);
    }

    @Test
    void startsWithTheValuesThatUsedToBeFixedInCode() throws Exception {
        read(login(admin), status().isOk())
                .andExpect(jsonPath("$.organizationName").value("HTX Nông Nghiệp Tháp Mười"))
                .andExpect(jsonPath("$.sessionHours").value(12))
                .andExpect(jsonPath("$.loginMaxFailures").value(5))
                .andExpect(jsonPath("$.loginBlockMinutes").value(15))
                .andExpect(jsonPath("$.activationLinkHours").value(72))
                .andExpect(jsonPath("$.pdfMaxMb").value(20))
                .andExpect(jsonPath("$.maintenanceEnabled").value(false))
                .andExpect(jsonPath("$.updatedByName").isEmpty());
    }

    @ParameterizedTest
    @EnumSource(
            value = Role.class,
            names = {"ADMIN"},
            mode = EnumSource.Mode.EXCLUDE)
    void everyOtherRoleCanNeitherReadNorChangeThem(Role role) throws Exception {
        String token = login(account(role));
        read(token, status().isForbidden());
        save(token, request(Map.of("sessionHours", 2))).andExpect(status().isForbidden());

        assertThat(jdbc.queryForObject("SELECT session_hours FROM public.system_settings", Integer.class))
                .isEqualTo(12);
    }

    @Test
    void changingThemRequiresSigningIn() throws Exception {
        mvc.perform(get(PATH)).andExpect(status().isUnauthorized());
        mvc.perform(put(PATH).contentType(MediaType.APPLICATION_JSON).content(body(request(Map.of()))))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void savedChangesAreReturnedAndAudited() throws Exception {
        String token = login(admin);
        save(token, request(Map.of("contactPhone", "0277 382 4567", "pdfMaxMb", 30, "reason", " Nâng mức ")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.contactPhone").value("0277 382 4567"))
                .andExpect(jsonPath("$.pdfMaxMb").value(30))
                .andExpect(jsonPath("$.updatedByName").value("Administrator"));

        Map<String, Object> event = jdbc.queryForMap(
                "SELECT actor_id, action_code, reason, before_data::text AS before, after_data::text AS after"
                        + " FROM public.audit_events WHERE entity_type = 'SYSTEM_SETTING'");
        assertThat(event.get("actor_id")).isEqualTo(admin.getId());
        assertThat(event.get("action_code")).isEqualTo("UPDATE");
        assertThat(event.get("reason")).isEqualTo("Nâng mức");
        assertThat(read((String) event.get("before")).get("pdfMaxMb").asInt()).isEqualTo(20);
        assertThat(read((String) event.get("after")).get("pdfMaxMb").asInt()).isEqualTo(30);
    }

    @Test
    void aStaleVersionIsRejectedSoTwoAdminsDoNotOverwriteEachOther() throws Exception {
        String token = login(admin);
        Map<String, Object> stale = request(Map.of("pdfMaxMb", 40));
        save(token, request(Map.of("pdfMaxMb", 30))).andExpect(status().isOk());

        save(token, stale)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));
        read(token, status().isOk()).andExpect(jsonPath("$.pdfMaxMb").value(30));
    }

    @ParameterizedTest
    @CsvSource({
        "sessionHours, session_hours, 0, 25",
        "loginMaxFailures, login_max_failures, 2, 11",
        "loginBlockMinutes, login_block_minutes, 4, 121",
        "activationLinkHours, activation_link_hours, 0, 169",
        "pdfMaxMb, pdf_max_mb, 0, 51"
    })
    void numbersOutsideTheAllowedRangeAreRejectedByTheApiAndTheDatabase(
            String field, String column, int tooLow, int tooHigh) throws Exception {
        String token = login(admin);
        for (int value : new int[] {tooLow, tooHigh}) {
            save(token, request(Map.of(field, value)))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
            assertThatThrownBy(() -> jdbc.update("UPDATE public.system_settings SET " + column + " = " + value))
                    .isInstanceOf(DataAccessException.class);
        }
        for (int value : new int[] {tooLow + 1, tooHigh - 1}) {
            save(token, request(Map.of(field, value))).andExpect(status().isOk());
        }
    }

    @Test
    void nameReasonAndContactsAreChecked() throws Exception {
        String token = login(admin);
        for (Map<String, Object> wrong : List.<Map<String, Object>>of(
                Map.of("organizationName", "  "),
                Map.of("reason", " "),
                Map.of("contactPhone", "abc"),
                Map.of("contactEmail", "khong-phai-email"))) {
            save(token, request(wrong)).andExpect(status().isBadRequest());
        }
        save(token, request(Map.of("contactPhone", "", "contactEmail", "")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.contactPhone").isEmpty());
    }

    @Test
    void anyoneCanReadTheNameContactsAndMaintenanceNoticeButNoSecurityNumbers() throws Exception {
        String token = login(admin);
        save(token, request(Map.of("maintenanceEnabled", true)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MAINTENANCE_MESSAGE_REQUIRED"));
        save(token, request(Map.of("maintenanceMessage", "Soạn sẵn", "contactPhone", "0277 382 4567")))
                .andExpect(status().isOk());
        mvc.perform(get(PATH + "/public"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.maintenanceMessage").isEmpty());

        save(token, request(Map.of("maintenanceEnabled", true, "maintenanceMessage", "Bảo trì tối nay")))
                .andExpect(status().isOk());
        String response = mvc.perform(get(PATH + "/public"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.maintenanceMessage").value("Bảo trì tối nay"))
                .andReturn()
                .getResponse()
                .getContentAsString();
        assertThat(read(response).propertyNames())
                .containsExactlyInAnyOrder("organizationName", "contactPhone", "contactEmail", "maintenanceMessage");
        // Bảo trì chỉ hiện thông báo, không khóa ai.
        login(operator);
    }

    @Test
    void theNextSignInUsesTheNewSessionLength() throws Exception {
        String token = login(admin);
        save(token, request(Map.of("sessionHours", 1))).andExpect(status().isOk());

        JsonNode session = read(attempt(PASSWORD)
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString());
        assertThat(Duration.between(
                        clock.instant(),
                        Instant.parse(session.get("refreshExpiresAt").asString())))
                .isBetween(Duration.ofMinutes(55), Duration.ofHours(1));
    }

    @Test
    void theNewFailureLimitAppliesAtOnce() throws Exception {
        String token = login(admin);
        save(token, request(Map.of("loginMaxFailures", 3, "loginBlockMinutes", 60)))
                .andExpect(status().isOk());
        for (int attempt = 0; attempt < 3; attempt++) {
            attempt("Wrong-Password-123").andExpect(status().isUnauthorized());
        }
        attempt(PASSWORD)
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.detail").value("Too many failed sign-in attempts; try again in 60 minutes"));
    }

    @Test
    void newActivationLinksUseTheNewLifetime() throws Exception {
        String token = login(admin);
        save(token, request(Map.of("activationLinkHours", 24))).andExpect(status().isOk());
        String id = read(mvc.perform(post("/api/v1/users")
                                .header("Authorization", bearer(token))
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(body(Map.of(
                                        "email",
                                        "khach@example.test",
                                        "fullName",
                                        "Khách Hàng",
                                        "roles",
                                        List.of("CUSTOMER"),
                                        "customerProfile",
                                        Map.of("displayName", "Trang trại")))))
                        .andExpect(status().isCreated())
                        .andReturn()
                        .getResponse()
                        .getContentAsString())
                .get("id")
                .asString();
        JsonNode link = read(
                mvc.perform(post("/api/v1/users/" + id + "/activation-link").header("Authorization", bearer(token)))
                        .andExpect(status().is2xxSuccessful())
                        .andReturn()
                        .getResponse()
                        .getContentAsString());
        assertThat(Duration.between(
                        clock.instant(), Instant.parse(link.get("expiresAt").asString())))
                .isBetween(Duration.ofHours(23), Duration.ofHours(24));
    }

    private UserAccount account(Role role) {
        return role == Role.OPERATOR
                ? operator
                : users.saveAndFlush(new UserAccount(
                        role.name().toLowerCase() + "@example.test",
                        role.label(),
                        passwords.encode(PASSWORD),
                        Set.of(role),
                        clock.instant()));
    }

    private Map<String, Object> request(Map<String, Object> changes) {
        Map<String, Object> request = new HashMap<>(Map.of(
                "organizationName", "HTX Nông Nghiệp Tháp Mười",
                "sessionHours", 12,
                "loginMaxFailures", 5,
                "loginBlockMinutes", 15,
                "activationLinkHours", 72,
                "pdfMaxMb", 20,
                "maintenanceEnabled", false,
                "reason", "Kiểm thử"));
        request.put("version", jdbc.queryForObject("SELECT version FROM public.system_settings", Long.class));
        request.putAll(changes);
        return request;
    }

    private ResultActions save(String token, Map<String, Object> request) throws Exception {
        return mvc.perform(put(PATH)
                .header("Authorization", bearer(token))
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(request)));
    }

    private ResultActions read(String token, ResultMatcher expected) throws Exception {
        return mvc.perform(get(PATH).header("Authorization", bearer(token))).andExpect(expected);
    }

    private ResultActions attempt(String password) throws Exception {
        return mvc.perform(post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(Map.of("email", operator.getEmail(), "password", password))));
    }
}
