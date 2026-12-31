package com.fivebros.backend.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;

import com.fivebros.backend.security.Role;
import com.fivebros.backend.support.ApiIntegrationTest;

class CustomerConsentIntegrationTest extends ApiIntegrationTest {

    private ResultActions answer(String token, Object body) throws Exception {
        return mvc.perform(post("/api/v1/me/consents")
                .header("Authorization", bearer(token))
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(body)));
    }

    private UserAccount customer() {
        return users.saveAndFlush(new UserAccount(
                "khach@example.test", "Khách", passwords.encode(PASSWORD), Set.of(Role.CUSTOMER), clock.instant()));
    }

    private JsonNode events(String action) throws Exception {
        return read(mvc.perform(get("/api/v1/audit-events")
                                .param("actionCode", action)
                                .header("Authorization", bearer(login(admin))))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString())
                .get("items");
    }

    @Test
    void bothAnswersAreKeptInTheAuditLogWithTheCustomerWhoGaveThem() throws Exception {
        UserAccount customer = customer();
        String token = login(customer);
        answer(token, Map.of("agreed", true, "items", List.of("FILE", "FIELD_ADDRESS"), "fileCount", 2))
                .andExpect(status().isNoContent());
        answer(token, Map.of("agreed", false, "items", List.of("PHONE"), "fileCount", 0))
                .andExpect(status().isNoContent());

        JsonNode given = events("CONSENT_GIVEN");
        assertThat(given.size()).isEqualTo(1);
        assertThat(given.get(0).get("actorId").asString())
                .isEqualTo(customer.getId().toString());
        assertThat(given.get(0).get("actorRole").asString()).isEqualTo("CUSTOMER");
        assertThat(given.get(0).get("after").get("consentItems").toString()).isEqualTo("[\"FILE\",\"FIELD_ADDRESS\"]");
        assertThat(given.get(0).get("after").get("fileCount").asInt()).isEqualTo(2);
        assertThat(events("CONSENT_DECLINED").size()).isEqualTo(1);
    }

    @Test
    void rejectsIncompleteAnswersAndStaff() throws Exception {
        String token = login(customer());
        answer(token, Map.of("items", List.of("FILE"), "fileCount", 1)).andExpect(status().isBadRequest());
        answer(token, Map.of("agreed", true, "items", List.of(), "fileCount", 0))
                .andExpect(status().isBadRequest());
        answer(token, Map.of("agreed", true, "items", List.of("FILE"), "fileCount", 0))
                .andExpect(status().isBadRequest());
        answer(login(operator), Map.of("agreed", true, "items", List.of("PHONE"), "fileCount", 0))
                .andExpect(status().isForbidden());
        assertThat(events("CONSENT_GIVEN").size()).isZero();
    }
}
