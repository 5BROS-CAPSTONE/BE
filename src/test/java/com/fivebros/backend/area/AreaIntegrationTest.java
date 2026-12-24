package com.fivebros.backend.area;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

import com.fivebros.backend.account.UserAccount;
import com.fivebros.backend.security.Role;
import com.fivebros.backend.support.ApiIntegrationTest;

class AreaIntegrationTest extends ApiIntegrationTest {
    @Autowired
    FieldRepository fields;

    @AfterEach
    void cleanAreas() {
        fields.deleteAllInBatch();
    }

    @Test
    void managerCreatesListsAndUpdatesCustomerManualFields() throws Exception {
        String token = managerToken();
        UUID customer = customer("customer");
        String field = read(createField(
                                token, customer, Map.of("name", "  Lô 1  ", "declaredArea", 1.5, "areaUnit", "HA"))
                        .andExpect(status().isCreated())
                        .andExpect(jsonPath("$.customerId").value(customer.toString()))
                        .andExpect(jsonPath("$.field.areaM2").value(15000))
                        .andExpect(jsonPath("$.field.areaHa").value(1.5))
                        .andExpect(jsonPath("$.field.areaSource").value("MANUAL"))
                        .andExpect(jsonPath("$.field.boundarySource").value("NONE"))
                        .andExpect(jsonPath("$.field.boundary").isEmpty())
                        .andExpect(jsonPath("$.field.perimeterM").isEmpty())
                        .andReturn()
                        .getResponse()
                        .getContentAsString())
                .get("field")
                .get("id")
                .asString();
        mvc.perform(get("/api/v1/fields/" + field).header("Authorization", bearer(token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.declaredAreaM2").value(15000));
        sendPut(
                        token,
                        "/fields/" + field,
                        Map.of(
                                "name",
                                "Lô mới",
                                "version",
                                0,
                                "declaredArea",
                                20000,
                                "referenceLatitude",
                                10.8,
                                "referenceLongitude",
                                106.7))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.areaM2").value(20000))
                .andExpect(jsonPath("$.version").value(1));
        mvc.perform(get("/api/v1/fields")
                        .param("customerId", customer.toString())
                        .param("search", "MỚI")
                        .header("Authorization", bearer(token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1));
        mvc.perform(get("/api/v1/fields")
                        .param("customerId", customer("another").toString())
                        .header("Authorization", bearer(token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(0));
    }

    @ParameterizedTest
    @EnumSource(
            value = Role.class,
            names = {"EXPERT", "OPERATOR", "TECHNICIAN", "CUSTOMER"})
    void otherRolesCannotReadWriteOrPreviewAreas(Role role) throws Exception {
        UserAccount actor = users.saveAndFlush(new UserAccount(
                role.name().toLowerCase() + "@area.test",
                role.label(),
                admin.getPasswordHash(),
                Set.of(role),
                clock.instant()));
        String token = login(actor);
        String id = UUID.randomUUID().toString();
        for (String path : List.of("/fields", "/fields/" + id)) {
            mvc.perform(get("/api/v1" + path).header("Authorization", bearer(token)))
                    .andExpect(status().isForbidden());
        }
        createField(token, UUID.randomUUID(), Map.of("name", "Denied", "declaredArea", 1))
                .andExpect(status().isForbidden());
        sendPost(token, "/fields/boundary/preview", Map.of("boundary", polygon()))
                .andExpect(status().isForbidden());
        sendPut(token, "/fields/" + id, Map.of("name", "Denied", "version", 0)).andExpect(status().isForbidden());
        sendPut(token, "/fields/" + id + "/boundary", Map.of("boundary", polygon(), "version", 0))
                .andExpect(status().isForbidden());
    }

    @Test
    void unauthenticatedRequestsAreRejected() throws Exception {
        mvc.perform(get("/api/v1/fields")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/fields")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void boundaryPreviewIsReadOnlyAndSavingRecalculatesMeasurements() throws Exception {
        String token = managerToken();
        sendPost(token, "/fields/boundary/preview", Map.of("boundary", polygon(), "computedAreaM2", 1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.vertexCount").value(4))
                .andExpect(jsonPath("$.computedAreaM2").value(greaterThan(10000.0)));
        assertThat(fields.count()).isZero();
        UUID customer = customer("customer");
        String saved = createField(
                        token,
                        customer,
                        Map.of(
                                "name",
                                "Rice",
                                "boundary",
                                polygon(),
                                "boundarySource",
                                "MANUAL_COORDINATES",
                                "declaredArea",
                                1,
                                "computedAreaM2",
                                1,
                                "perimeterM",
                                1))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.field.boundarySource").value("MANUAL_COORDINATES"))
                .andExpect(jsonPath("$.field.areaSource").value("BOUNDARY"))
                .andExpect(jsonPath("$.field.declaredAreaM2").value(1))
                .andExpect(jsonPath("$.field.areaM2").value(greaterThan(10000.0)))
                .andReturn()
                .getResponse()
                .getContentAsString();
        String fieldId = read(saved).get("field").get("id").asString();
        sendPut(token, "/fields/" + fieldId, Map.of("name", "Rice renamed", "version", 0))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.boundarySource").value("MANUAL_COORDINATES"));
        sendPut(token, "/fields/" + fieldId, Map.of("name", "Rice", "version", 1, "declaredArea", 12))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BOUNDARY_AREA_READ_ONLY"));
        sendPut(token, "/fields/" + fieldId + "/boundary", Map.of("version", 1, "boundary", invalidPolygon()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_BOUNDARY"));
        mvc.perform(get("/api/v1/fields/" + fieldId).header("Authorization", bearer(token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.boundarySource").value("MANUAL_COORDINATES"));
        sendPut(token, "/fields/" + fieldId + "/boundary", Map.of("version", 1, "boundary", polygon()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(2))
                .andExpect(jsonPath("$.boundarySource").value("MANUAL_COORDINATES"));
        sendPut(token, "/fields/" + fieldId + "/boundary", Map.of("version", 1, "boundary", polygon()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));
    }

    @Test
    void validatesAreaReferencePaginationAndMissingResources() throws Exception {
        String token = managerToken();
        UUID customer = customer("customer");
        for (Map<String, Object> payload : List.<Map<String, Object>>of(
                Map.of("name", "No area"),
                Map.of("name", "Zero", "declaredArea", 0),
                Map.of("name", "Negative", "declaredArea", -1),
                Map.of("name", "Unit only", "areaUnit", "HA"),
                Map.of("name", "Reference only", "referenceLatitude", 10, "declaredArea", 1),
                Map.of("name", "Bad reference", "referenceLatitude", 91, "referenceLongitude", 10, "declaredArea", 1),
                Map.of("name", "No geometry", "boundarySource", "KML", "declaredArea", 1),
                Map.of("name", " ", "declaredArea", 1),
                Map.of("name", "Bad unit", "declaredArea", 1, "areaUnit", "ACRE"))) {
            createField(token, customer, payload).andExpect(status().isBadRequest());
        }
        assertThat(fields.count()).isZero();
        mvc.perform(get("/api/v1/fields").param("size", "101").header("Authorization", bearer(token)))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/fields").param("page", "-1").header("Authorization", bearer(token)))
                .andExpect(status().isBadRequest());
        String missing = UUID.randomUUID().toString();
        mvc.perform(get("/api/v1/fields/" + missing).header("Authorization", bearer(token)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("FIELD_NOT_FOUND"));
    }

    @Test
    void manualFieldCanAcquireBoundaryAndStaleEditsNeverOverwriteNewData() throws Exception {
        String token = managerToken();
        UUID customer = customer("customer");
        String fieldId = read(createField(token, customer, Map.of("name", "Plot", "declaredArea", 100))
                        .andExpect(status().isCreated())
                        .andReturn()
                        .getResponse()
                        .getContentAsString())
                .get("field")
                .get("id")
                .asString();
        sendPut(token, "/fields/" + fieldId + "/boundary", Map.of("boundary", polygon(), "version", 0))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.areaSource").value("BOUNDARY"))
                .andExpect(jsonPath("$.declaredAreaM2").value(100));
        sendPut(token, "/fields/" + fieldId, Map.of("name", "Stale", "version", 0))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));
    }

    @Test
    void simultaneousFieldUpdatesAllowOnlyOneWriter() throws Exception {
        String token = managerToken();
        UUID customer = customer("customer");
        String fieldId = read(createField(token, customer, Map.of("name", "Concurrent", "declaredArea", 1))
                        .andExpect(status().isCreated())
                        .andReturn()
                        .getResponse()
                        .getContentAsString())
                .get("field")
                .get("id")
                .asString();
        CountDownLatch start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var a = executor.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return sendPut(token, "/fields/" + fieldId, Map.of("name", "Writer A", "version", 0))
                        .andReturn()
                        .getResponse()
                        .getStatus();
            });
            var b = executor.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return sendPut(token, "/fields/" + fieldId, Map.of("name", "Writer B", "version", 0))
                        .andReturn()
                        .getResponse()
                        .getStatus();
            });
            start.countDown();
            assertThat(List.of(a.get(10, TimeUnit.SECONDS), b.get(10, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(200, 409);
        } finally {
            start.countDown();
        }
    }

    @Test
    void swaggerExposesAreaContractsAndHidesJwtPrincipal() throws Exception {
        mvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/api/v1/farms']").doesNotExist())
                .andExpect(jsonPath("$.paths['/api/v1/fields'].post").exists())
                .andExpect(
                        jsonPath("$.paths['/api/v1/fields/import-kml/preview']").doesNotExist())
                .andExpect(jsonPath("$.components.schemas.PolygonGeometry.properties.coordinates")
                        .exists())
                .andExpect(jsonPath("$.components.schemas.Jwt").doesNotExist());
    }

    private String managerToken() throws Exception {
        return login(users.saveAndFlush(new UserAccount(
                "manager@area.test", "Manager", admin.getPasswordHash(), Set.of(Role.MANAGER), clock.instant())));
    }

    private UUID customer(String name) {
        return users.saveAndFlush(new UserAccount(
                        name + "@area.test", name, admin.getPasswordHash(), Set.of(Role.CUSTOMER), clock.instant()))
                .getId();
    }

    private ResultActions createField(String token, UUID customer, Map<String, ?> payload) throws Exception {
        return sendPost(
                token, "/fields", Map.of("customerId", customer, "reason", "Test field creation", "field", payload));
    }

    private ResultActions sendPost(String token, String path, Object payload) throws Exception {
        return mvc.perform(post("/api/v1" + path)
                .header("Authorization", bearer(token))
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(payload)));
    }

    private ResultActions sendPut(String token, String path, Map<String, ?> payload) throws Exception {
        Map<String, Object> request = new java.util.HashMap<>(payload);
        request.put("reason", "Test field update");
        return mvc.perform(put("/api/v1" + path)
                .header("Authorization", bearer(token))
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(request)));
    }

    private Map<String, Object> polygon() {
        return Map.of(
                "type",
                "Polygon",
                "coordinates",
                List.of(List.of(
                        List.of(106.7, 10.8),
                        List.of(106.701, 10.8),
                        List.of(106.701, 10.801),
                        List.of(106.7, 10.801))));
    }

    private Map<String, Object> invalidPolygon() {
        return Map.of(
                "type",
                "Polygon",
                "coordinates",
                List.of(List.of(List.of(0, 0), List.of(1, 1), List.of(1, 0), List.of(0, 1))));
    }

    private org.hamcrest.Matcher<Double> greaterThan(double number) {
        return org.hamcrest.Matchers.greaterThan(number);
    }
}
