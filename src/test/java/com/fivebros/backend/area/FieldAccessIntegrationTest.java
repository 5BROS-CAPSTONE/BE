package com.fivebros.backend.area;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.fivebros.backend.account.UserAccount;
import com.fivebros.backend.security.Role;
import com.fivebros.backend.support.ApiIntegrationTest;

/** AUTH-03: khách chỉ đọc được cánh đồng và tài liệu của mình; thao tác trên cánh đồng chỉ dành cho Manager. */
class FieldAccessIntegrationTest extends ApiIntegrationTest {
    @Autowired
    FieldRepository fields;

    @Autowired
    JdbcTemplate db;

    private String owner;
    private String stranger;
    private UserAccount ownerAccount;
    private String field;

    @BeforeEach
    void createFieldOfTheOwner() throws Exception {
        ownerAccount = account("field-owner", Role.CUSTOMER);
        owner = bearer(login(ownerAccount));
        stranger = bearer(login(account("field-stranger", Role.CUSTOMER)));
        String response = mvc.perform(
                        withJson(post("/api/v1/fields"), bearer(login(account("field-manager", Role.MANAGER))))
                                .content(body(Map.of(
                                        "customerId",
                                        ownerAccount.getId(),
                                        "reason",
                                        "Access test",
                                        "field",
                                        Map.of("name", "Owner field", "declaredArea", 1, "areaUnit", "HA")))))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString();
        field = read(response).get("field").get("id").asString();
    }

    @AfterEach
    void clearTicketsAndFields() {
        clearAuditEvents();
        for (String table : List.of("ticket_messages", "ticket_events", "field_requests", "tickets")) {
            db.update("DELETE FROM public." + table);
        }
        fields.deleteAllInBatch();
    }

    @Test
    void customerCannotReachAnotherCustomersFieldByFilterOrSearch() throws Exception {
        for (String name : List.of("customerId", "search")) {
            String value = name.equals("customerId") ? ownerAccount.getId().toString() : "Owner";
            mvc.perform(get("/api/v1/me/fields").param(name, value).header("Authorization", stranger))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.totalElements").value(0));
            mvc.perform(get("/api/v1/me/fields").param(name, value).header("Authorization", owner))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.totalElements").value(1));
        }
        mvc.perform(get("/api/v1/me/fields/" + field).header("Authorization", stranger))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("FIELD_NOT_FOUND"));
    }

    @ParameterizedTest
    @EnumSource(value = Role.class, mode = EnumSource.Mode.EXCLUDE, names = "MANAGER")
    void onlyManagerUsesTheManagementEndpoints(Role role) throws Exception {
        // Kể cả chủ cánh đồng cũng phải đi qua phiếu, không sửa trực tiếp.
        String token = role == Role.CUSTOMER ? owner : bearer(login(account("denied-" + role, role)));
        String path = "/api/v1/fields/" + field;
        Map<String, Object> boundary = Map.of(
                "type",
                "Polygon",
                "coordinates",
                List.of(List.of(List.of(105.0, 10.0), List.of(105.001, 10.0), List.of(105.001, 10.001))));
        for (String url : List.of("/api/v1/fields", path, path + "/details", path + "/deactivation-impact")) {
            mvc.perform(get(url).header("Authorization", token)).andExpect(status().isForbidden());
        }
        denied(put(path), token, Map.of("name", "Changed", "version", 0, "reason", "x"));
        denied(put(path + "/boundary"), token, Map.of("boundary", boundary, "version", 0, "reason", "x"));
        denied(post(path + "/deactivate"), token, Map.of("version", 0, "reason", "x"));

        Field unchanged = fields.findById(UUID.fromString(field)).orElseThrow();
        assertThat(unchanged.getName()).isEqualTo("Owner field");
        assertThat(unchanged.getDeactivatedAt()).isNull();
    }

    @ParameterizedTest
    @EnumSource(value = Role.class, mode = EnumSource.Mode.EXCLUDE, names = "CUSTOMER")
    void internalRolesCannotUseTheCustomerEndpoints(Role role) throws Exception {
        String token = bearer(login(account("internal-" + role, role)));
        mvc.perform(get("/api/v1/me/fields").header("Authorization", token)).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/me/fields/" + field).header("Authorization", token))
                .andExpect(status().isForbidden());
    }

    @Test
    void customerCannotSeeTheFieldRequestOrLandDocumentsOfAnotherCustomer() throws Exception {
        String created = mvc.perform(withJson(post("/api/v1/tickets"), owner)
                        .content(body(Map.of("kind", "FIELD_REQUEST", "title", "Private"))))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString();
        String ticket = "/api/v1/tickets/" + read(created).get("id").asString();

        mvc.perform(get(ticket + "/attachments").header("Authorization", owner)).andExpect(status().isOk());
        for (String url : List.of(
                ticket,
                ticket + "/history",
                ticket + "/comments",
                ticket + "/attachments",
                ticket + "/attachments/" + UUID.randomUUID())) {
            mvc.perform(get(url).header("Authorization", stranger))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("TICKET_NOT_FOUND"));
        }
        mvc.perform(post(ticket + "/attachments")
                        .param("version", "0")
                        .param("fileName", "proof.pdf")
                        .header("Authorization", stranger)
                        .contentType(MediaType.APPLICATION_PDF)
                        .content("%PDF-1.4".getBytes()))
                .andExpect(status().isNotFound());
        mvc.perform(withJson(post(ticket + "/field-execution"), owner)
                        .content(body(Map.of("version", 0, "fieldVersion", 0))))
                .andExpect(status().isForbidden());
    }

    private void denied(MockHttpServletRequestBuilder request, String token, Map<String, ?> payload) throws Exception {
        mvc.perform(withJson(request, token).content(body(payload))).andExpect(status().isForbidden());
    }

    private static MockHttpServletRequestBuilder withJson(MockHttpServletRequestBuilder request, String token) {
        return request.header("Authorization", token).contentType(MediaType.APPLICATION_JSON);
    }

    private UserAccount account(String name, Role role) {
        return users.saveAndFlush(new UserAccount(
                name.toLowerCase() + "@example.test", name, admin.getPasswordHash(), Set.of(role), clock.instant()));
    }
}
