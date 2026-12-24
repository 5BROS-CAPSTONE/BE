package com.fivebros.backend.operating;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.ResultActions;

import com.fivebros.backend.account.UserAccount;
import com.fivebros.backend.security.Role;
import com.fivebros.backend.support.ApiIntegrationTest;

class OperatingConfigIntegrationTest extends ApiIntegrationTest {

    private static final String PATH = "/api/v1/operating-config";

    @Autowired
    JdbcTemplate jdbc;

    /** created_by trỏ vào user_accounts, nên phải dọn trước khi test sau xóa tài khoản. */
    @AfterEach
    void removeVersions() {
        jdbc.update("DELETE FROM public.operating_config_versions");
    }

    @Test
    void startsEmptyInsteadOfInventingNumbers() throws Exception {
        readConfig(login(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.current").isEmpty())
                .andExpect(jsonPath("$.versions").isEmpty());
    }

    @Test
    void eachSaveAppliesAtOnceAndKeepsTheOldVersionUnchanged() throws Exception {
        String token = login(account(Role.EXPERT));
        save(token, 0, " Lần đầu ", Map.of())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.current.versionNo").value(1))
                .andExpect(jsonPath("$.current.reason").value("Lần đầu"))
                .andExpect(jsonPath("$.current.createdByName").value(Role.EXPERT.label()));
        save(token, 1, "Bay xa hơn", Map.of("energyReservePercent", 12.5, "weatherTtlMinutes", 45))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.current.versionNo").value(2))
                .andExpect(jsonPath("$.current.values.energyReservePercent").value(12.5))
                .andExpect(jsonPath("$.current.values.weatherTtlMinutes").value(45))
                .andExpect(jsonPath("$.current.values.socTtlMinutes").value(7))
                .andExpect(jsonPath("$.versions.length()").value(2))
                .andExpect(jsonPath("$.versions[1].values.energyReservePercent").value(11))
                .andExpect(jsonPath("$.versions[1].retiredAt").isNotEmpty());

        assertThat(jdbc.queryForList(
                        "SELECT entity_key || ' ' || action_code || ' ' || reason FROM public.audit_events"
                                + " WHERE entity_type = 'OPERATING_CONFIG' ORDER BY occurred_at",
                        String.class))
                .containsExactly("v1 CREATE Lần đầu", "v2 UPDATE Bay xa hơn");
    }

    @Test
    void aSaveBasedOnAnOldVersionIsRejected() throws Exception {
        String token = login(account(Role.EXPERT));
        save(token, 0, "Lần đầu", Map.of()).andExpect(status().isOk());
        save(token, 0, "Đè lên", Map.of("socTtlMinutes", 9))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));
        readConfig(token).andExpect(jsonPath("$.current.values.socTtlMinutes").value(7));
    }

    @ParameterizedTest
    @CsvSource({
        "weatherTtlMinutes, 0, 1441",
        "socTtlMinutes, 0, 1441",
        "sohMaxAgeDays, 0, 366",
        "energyReservePercent, 0, 100",
        "chargeRatePercentPerMinute, 0, 20.1",
        "chargeTargetPercent, 0, 100.1"
    })
    void impossibleNumbersAreRejected(String field, double tooLow, double tooHigh) throws Exception {
        String token = login(account(Role.EXPERT));
        for (double wrong : new double[] {tooLow, tooHigh}) {
            save(token, 0, "Thử", Map.of(field, wrong)).andExpect(status().isBadRequest());
        }
    }

    @Test
    void everyNumberAndTheReasonAreRequired() throws Exception {
        String token = login(account(Role.EXPERT));
        save(token, 0, " ", Map.of()).andExpect(status().isBadRequest());
        for (String field : values(Map.of()).keySet()) {
            Map<String, Object> missing = values(Map.of());
            missing.remove(field);
            send(token, Map.of("values", missing, "reason", "Thử", "baseVersionNo", 0))
                    .andExpect(status().isBadRequest());
        }
    }

    @ParameterizedTest
    @EnumSource(Role.class)
    void onlyTheExpertChangesThemAndCustomersSeeNothing(Role role) throws Exception {
        String token = login(role == Role.ADMIN ? admin : role == Role.OPERATOR ? operator : account(role));
        readConfig(token).andExpect(role == Role.CUSTOMER ? status().isForbidden() : status().isOk());
        save(token, 0, "Thử", Map.of()).andExpect(role == Role.EXPERT ? status().isOk() : status().isForbidden());
    }

    @Test
    void signingInIsRequired() throws Exception {
        mvc.perform(get(PATH)).andExpect(status().isUnauthorized());
    }

    /** Số chỉ để kiểm thử, không phải giá trị nghiệp vụ. */
    private static Map<String, Object> values(Map<String, Object> changes) {
        Map<String, Object> values = new HashMap<>(Map.of(
                "weatherTtlMinutes", 5,
                "socTtlMinutes", 7,
                "sohMaxAgeDays", 9,
                "energyReservePercent", 11,
                "chargeRatePercentPerMinute", 1.5,
                "chargeTargetPercent", 95));
        values.putAll(changes);
        return values;
    }

    private UserAccount account(Role role) {
        return users.saveAndFlush(new UserAccount(
                role.name().toLowerCase() + "@example.test",
                role.label(),
                passwords.encode(PASSWORD),
                Set.of(role),
                clock.instant()));
    }

    private ResultActions readConfig(String token) throws Exception {
        return mvc.perform(get(PATH).header("Authorization", bearer(token)));
    }

    private ResultActions save(String token, int base, String reason, Map<String, Object> changes) throws Exception {
        return send(token, Map.of("values", values(changes), "reason", reason, "baseVersionNo", base));
    }

    private ResultActions send(String token, Map<String, Object> request) throws Exception {
        return mvc.perform(put(PATH)
                .header("Authorization", bearer(token))
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(request)));
    }
}
