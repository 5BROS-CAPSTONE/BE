package com.fivebros.backend.ticket;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.fivebros.backend.account.UserAccount;
import com.fivebros.backend.security.Role;
import com.fivebros.backend.support.ApiIntegrationTest;

class ManagerFieldDraftIntegrationTest extends ApiIntegrationTest {
    @Autowired
    JdbcTemplate db;

    @Autowired
    PlatformTransactionManager transactions;

    @TempDir
    static Path storage;

    @DynamicPropertySource
    static void storageDirectory(DynamicPropertyRegistry properties) {
        properties.add("S8_ATTACHMENT_DIRECTORY", () -> storage.toAbsolutePath().toString());
    }

    @Test
    void onlyTheManagerWhoStartedTheDraftCanSubmitAndCustomerOwnsTheResult() throws Exception {
        var customer = account("s7-delegated-owner", Role.CUSTOMER);
        var manager = account("s7-delegated-manager", Role.MANAGER);
        var other = account("s7-delegated-other", Role.MANAGER);
        String owner = bearer(login(customer));
        String staff = bearer(login(manager));
        String second = bearer(login(other));
        String root = "/api/v1/tickets";
        String search = root + "/customers/search";
        send(post(search), owner, Map.of("phone", "0900012345")).andExpect(status().isForbidden());
        mvc.perform(get(root + "/customers").header("Authorization", staff)).andExpect(status().isOk());
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            try {
                String path = root + "/customers/" + customer.getId() + "/field-drafts";
                String draft = read(send(post(path), staff, Map.of("kind", "FIELD_REQUEST", "title", "S7"))
                                .andExpect(status().isCreated())
                                .andReturn()
                                .getResponse()
                                .getContentAsString())
                        .get("id")
                        .asString();
                String url = root + "/" + draft;
                mvc.perform(get(url).header("Authorization", owner)).andExpect(status().is4xxClientError());
                mvc.perform(get(url).header("Authorization", second)).andExpect(status().is4xxClientError());
                db.update(
                        "INSERT INTO public.customer_profiles (user_id, display_name, phone, created_at) VALUES (?, 'S7', ?, now()) ON CONFLICT(user_id) DO UPDATE SET phone = excluded.phone",
                        customer.getId(),
                        "0900012345");
                send(post(search), staff, Map.of("phone", "0900012345"))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$[0].phoneSuffix").value("2345"))
                        .andExpect(jsonPath("$[0].phone").doesNotExist());
                UUID target = field(customer.getId());
                String update = "/api/v1/fields/" + target;
                send(
                                put(update),
                                staff,
                                Map.of(
                                        "name",
                                        "Edited",
                                        "version",
                                        0,
                                        "reason",
                                        "S7",
                                        "boundary",
                                        Map.of(
                                                "type",
                                                "Polygon",
                                                "coordinates",
                                                java.util.List.of(java.util.List.of(
                                                        java.util.List.of(105, 10), java.util.List.of(105, 10))))))
                        .andExpect(status().isBadRequest());
                mvc.perform(get(update).header("Authorization", staff))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.name").value("Field"))
                        .andExpect(jsonPath("$.version").value(0));
                send(
                                put(update),
                                staff,
                                Map.of(
                                        "name",
                                        "Edited",
                                        "version",
                                        0,
                                        "reason",
                                        "S7",
                                        "boundary",
                                        Map.of(
                                                "type",
                                                "Polygon",
                                                "coordinates",
                                                java.util.List.of(java.util.List.of(
                                                        java.util.List.of(105, 10),
                                                        java.util.List.of(105.001, 10),
                                                        java.util.List.of(105.001, 10.001),
                                                        java.util.List.of(105, 10))))))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.name").value("Edited"))
                        .andExpect(jsonPath("$.boundary.type").value("Polygon"));
                save(draft, staff, 0, Map.of("action", "EDIT_FIELD", "targetFieldId", target, "declaredAreaM2", 200))
                        .andExpect(status().isOk());
                var png = java.util.Base64.getDecoder()
                        .decode(
                                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jR38AAAAASUVORK5CYII=");

                mvc.perform(post(url + "/attachments")
                                .param("version", "1")
                                .param("fileName", "proof.png")
                                .header("Authorization", staff)
                                .contentType(MediaType.IMAGE_PNG)
                                .content(png))
                        .andExpect(status().isCreated());
                action(draft, staff, 1, "SUBMIT").andExpect(status().isOk());
                mvc.perform(get(url + "/attachments").header("Authorization", owner))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$[0].fileName").value("proof.png"));
                mvc.perform(get(url).header("Authorization", owner))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.ticket.customerId")
                                .value(customer.getId().toString()));
                action(draft, staff, 2, "START_REVIEW").andExpect(status().isOk());
                action(draft, staff, 3, "ACCEPT").andExpect(status().isOk());
                var proposed = Map.of(
                        "action", "EDIT_FIELD", "targetFieldId", target, "name", "New field", "declaredAreaM2", 180);
                send(
                                post(url + "/actions"),
                                staff,
                                Map.of(
                                        "version",
                                        4,
                                        "action",
                                        "PROPOSE_CHANGE",
                                        "field",
                                        proposed,
                                        "reason",
                                        "Remeasured"))
                        .andExpect(status().isOk());
                var detail = read(mvc.perform(get(url).header("Authorization", owner))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.field.areaM2").value(200))
                        .andReturn()
                        .getResponse()
                        .getContentAsString());
                var waiting =
                        detail.get("revisions").get(detail.get("revisions").size() - 1);
                org.junit.jupiter.api.Assertions.assertEquals(
                        "WAITING_CUSTOMER", waiting.get("status").asString());
                org.junit.jupiter.api.Assertions.assertEquals(
                        180, waiting.get("field").get("declaredAreaM2").asInt());
                send(
                                post(url + "/actions"),
                                owner,
                                Map.of(
                                        "version",
                                        5,
                                        "action",
                                        "ACCEPT_CHANGE",
                                        "revisionNo",
                                        waiting.get("number").asInt()))
                        .andExpect(status().isOk());
                mvc.perform(get(url).header("Authorization", owner))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.field.areaM2").value(180))
                        .andExpect(jsonPath("$.field.name").value("New field"));
            } catch (Exception e) {
                throw new AssertionError(e);
            } finally {
                tx.setRollbackOnly();
            }
        });
    }

    private UUID field(UUID customer) {
        UUID id = UUID.randomUUID();
        db.update("""
                INSERT INTO fields (id, customer_id, name, boundary_source, declared_area_m2, area_source,
                    created_by, updated_by, created_at, updated_at, deactivated_at)
                VALUES (?, ?, 'Field', 'NONE', 100, 'MANUAL', ?, ?, now(), now(), ?)
                """, id, customer, admin.getId(), admin.getId(), null);
        return id;
    }

    private ResultActions save(String ticket, String customer, long version, Map<String, ?> field) throws Exception {
        return send(put(path(ticket) + "/draft"), customer, Map.of("version", version, "title", "S7", "field", field));
    }

    private ResultActions action(String id, String actor, long version, String action) throws Exception {
        return send(post(path(id) + "/actions"), actor, Map.of("version", version, "action", action));
    }

    private static String path(String id) {
        return "/api/v1/tickets/" + id;
    }

    private ResultActions send(MockHttpServletRequestBuilder request, String token, Map<String, ?> payload)
            throws Exception {
        return mvc.perform(request.header("Authorization", token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(payload)));
    }

    private UserAccount account(String name, Role role) {
        return users.saveAndFlush(
                new UserAccount(name + "@example.test", name, admin.getPasswordHash(), Set.of(role), clock.instant()));
    }
}
