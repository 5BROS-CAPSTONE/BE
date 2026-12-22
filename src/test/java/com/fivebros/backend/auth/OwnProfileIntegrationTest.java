package com.fivebros.backend.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;

import com.fivebros.backend.account.CustomerProfile;
import com.fivebros.backend.account.UserAccount;
import com.fivebros.backend.security.Role;
import com.fivebros.backend.support.ApiIntegrationTest;

class OwnProfileIntegrationTest extends ApiIntegrationTest {

    @Test
    void staffChangeOnlyTheirNameEvenWhenTheySendOtherFields() throws Exception {
        String token = login(operator);
        update(
                        token,
                        Map.of(
                                "fullName", " Tên Mới ",
                                "email", "hacker@example.test",
                                "roles", Set.of("ADMIN"),
                                "status", "DISABLED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fullName").value("Tên Mới"))
                .andExpect(jsonPath("$.email").value(operator.getEmail()))
                .andExpect(jsonPath("$.roles[0]").value("OPERATOR"))
                .andExpect(jsonPath("$.status").value("ACTIVE"));

        JsonNode event = lastUpdate();
        assertThat(event.get("actorId").asString()).isEqualTo(operator.getId().toString());
        assertThat(event.get("actorRole").asString()).isEqualTo("OPERATOR");
        assertThat(event.get("before").get("fullName").asString()).isEqualTo("Operator");
        assertThat(event.get("after").get("fullName").asString()).isEqualTo("Tên Mới");
    }

    @Test
    void customersAlsoChangeTheirCustomerProfile() throws Exception {
        UserAccount customer = users.saveAndFlush(new UserAccount(
                "customer@example.test", "Khách", admin.getPasswordHash(), Set.of(Role.CUSTOMER), clock.instant()));
        customerProfiles.saveAndFlush(new CustomerProfile(customer.getId(), "HTX cũ", "0901234567", clock.instant()));
        String token = login(customer);

        update(token, Map.of("fullName", "Khách", "customerProfile", Map.of("displayName", "HTX mới", "phone", "")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.customerProfile.displayName").value("HTX mới"))
                .andExpect(jsonPath("$.customerProfile.phone").isEmpty());
        assertThat(lastUpdate()
                        .get("before")
                        .get("customerProfile")
                        .get("phone")
                        .asString())
                .isEqualTo("0901234567");

        update(token, Map.of("fullName", "Khách Hai"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.customerProfile.displayName").value("HTX mới"));
    }

    @Test
    void invalidOrAnonymousUpdatesAreRejected() throws Exception {
        String token = login(operator);
        update(token, Map.of("fullName", " ")).andExpect(status().isBadRequest());
        update(token, Map.of("fullName", "a".repeat(121))).andExpect(status().isBadRequest());
        update(token, Map.of("fullName", "Tên", "customerProfile", Map.of("displayName", "HTX")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CUSTOMER_PROFILE_NOT_ALLOWED"));
        mvc.perform(put("/api/v1/auth/me")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(Map.of("fullName", "Tên"))))
                .andExpect(status().isUnauthorized());
        assertThat(users.findById(operator.getId()).orElseThrow().getFullName()).isEqualTo("Operator");
    }

    private ResultActions update(String token, Map<String, ?> payload) throws Exception {
        return mvc.perform(put("/api/v1/auth/me")
                .header("Authorization", bearer(token))
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(payload)));
    }

    private JsonNode lastUpdate() throws Exception {
        return read(mvc.perform(get("/api/v1/audit-events?actionCode=UPDATE&entityType=USER_ACCOUNT")
                                .header("Authorization", bearer(login(admin))))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString())
                .get("items")
                .get(0);
    }
}
