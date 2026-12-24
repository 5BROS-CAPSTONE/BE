package com.fivebros.backend.area;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.fivebros.backend.account.UserAccount;
import com.fivebros.backend.security.Role;
import com.fivebros.backend.support.ApiIntegrationTest;

class CustomerFieldsIntegrationTest extends ApiIntegrationTest {
    @Autowired
    FieldRepository fields;

    @AfterEach
    void clearFields() {
        fields.deleteAllInBatch();
    }

    @Test
    void managerCreatesAndMaintainsCustomerFieldWhileOnlyItsOwnerHasCustomerAccess() throws Exception {
        var manager = bearer(login(account("s7-manager", Role.MANAGER)));
        var customer = account("s7-customer", Role.CUSTOMER);
        var other = account("s7-other", Role.CUSTOMER);
        var customerToken = bearer(login(customer));
        var otherToken = bearer(login(other));
        var adminToken = bearer(login(admin));
        var request = Map.of(
                "customerId",
                customer.getId(),
                "address",
                "District 1",
                "reason",
                "Validated field record",
                "field",
                Map.of("name", "Rice field", "declaredArea", 1.5, "areaUnit", "HA"));

        mvc.perform(get("/api/v1/me/fields")).andExpect(status().isUnauthorized());
        send(post("/api/v1/fields"), adminToken, request).andExpect(status().isForbidden());
        send(post("/api/v1/fields"), customerToken, request).andExpect(status().isForbidden());
        send(
                        post("/api/v1/fields"),
                        manager,
                        Map.of("customerId", admin.getId(), "reason", "Invalid owner", "field", request.get("field")))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("CUSTOMER_NOT_FOUND"));
        var response = send(post("/api/v1/fields"), manager, request)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.customerId").value(customer.getId().toString()))
                .andExpect(jsonPath("$.field.areaM2").value(15000))
                .andReturn()
                .getResponse()
                .getContentAsString();
        String field = read(response).get("field").get("id").asString();
        assertThat(fields.findById(UUID.fromString(field)).orElseThrow().getCustomerId())
                .isEqualTo(customer.getId());

        mvc.perform(get("/api/v1/fields")
                        .param("customerId", customer.getId().toString())
                        .header("Authorization", manager))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1));
        mvc.perform(get("/api/v1/fields/" + field + "/details").header("Authorization", manager))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.address").value("District 1"));
        mvc.perform(get("/api/v1/fields/" + field + "/deactivation-impact").header("Authorization", manager))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.inFlight").value(false))
                .andExpect(jsonPath("$.affectedFlights").isEmpty());
        mvc.perform(get("/api/v1/fields/" + field).header("Authorization", adminToken))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/me/fields").param("active", "true").header("Authorization", customerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].field.id").value(field));
        mvc.perform(get("/api/v1/me/fields").header("Authorization", otherToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(0));
        mvc.perform(get("/api/v1/me/fields/" + field).header("Authorization", otherToken))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/me/fields/" + field).header("Authorization", customerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"));

        var updated = Map.of("name", "Rice renamed", "version", 0, "address", "District 2");
        send(put("/api/v1/fields/" + field), manager, updated)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("REASON_OR_TICKET_REQUIRED"));
        send(
                        put("/api/v1/fields/" + field),
                        manager,
                        Map.of(
                                "name",
                                "Rice renamed",
                                "version",
                                0,
                                "address",
                                "District 2",
                                "reason",
                                "Corrected address"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(1));
        send(post("/api/v1/fields/" + field + "/deactivate"), manager, Map.of("version", 0, "reason", "No longer used"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));
        send(post("/api/v1/fields/" + field + "/deactivate"), manager, Map.of("version", 1, "reason", "No longer used"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("INACTIVE"))
                .andExpect(jsonPath("$.deactivatedBy").isNotEmpty());
        send(put("/api/v1/fields/" + field), manager, Map.of("name", "Cannot edit", "version", 2, "reason", "test"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("FIELD_INACTIVE"));
        mvc.perform(get("/api/v1/me/fields").param("active", "true").header("Authorization", customerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(0));
    }

    @Test
    void rejectsKmlForNewWritesAndValidatesManualBoundary() throws Exception {
        var manager = bearer(login(account("s7-manager", Role.MANAGER)));
        var boundary = Map.of(
                "type",
                "Polygon",
                "coordinates",
                List.of(List.of(
                        List.of(105.0, 10.0),
                        List.of(105.001, 10.0),
                        List.of(105.001, 10.001),
                        List.of(105.0, 10.001))));
        send(post("/api/v1/fields/boundary/preview"), manager, Map.of("boundary", boundary, "boundarySource", "KML"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_BOUNDARY"));
        send(post("/api/v1/fields/boundary/preview"), manager, Map.of("boundary", boundary))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.vertexCount").value(4));
        send(post("/api/v1/fields/import-kml/preview"), manager, Map.of()).andExpect(status().isNotFound());
    }

    private UserAccount account(String name, Role role) {
        return users.saveAndFlush(
                new UserAccount(name + "@example.test", name, admin.getPasswordHash(), Set.of(role), clock.instant()));
    }

    private ResultActions send(MockHttpServletRequestBuilder request, String token, Object payload) throws Exception {
        return mvc.perform(request.header("Authorization", token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(payload)));
    }
}
