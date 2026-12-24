package com.fivebros.backend.ticket;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.nio.file.Path;
import java.sql.Timestamp;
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

class S7FieldRequestIntegrationTest extends ApiIntegrationTest {
    @TempDir
    static Path storage;

    @Autowired
    JdbcTemplate db;

    @Autowired
    PlatformTransactionManager transactions;

    @DynamicPropertySource
    static void storageDirectory(DynamicPropertyRegistry properties) {
        properties.add("S8_ATTACHMENT_DIRECTORY", () -> storage.toAbsolutePath().toString());
    }

    @Test
    void customerSubmitsOnlyOwnActiveFieldsWithoutAFarmAndManagerAppliesThem() throws Exception {
        UserAccount owner = account("s7-owner", Role.CUSTOMER);
        UserAccount other = account("s7-neighbor", Role.CUSTOMER);
        UserAccount manager = account("s7-ticket-manager", Role.MANAGER);
        String customer = bearer(login(owner));
        String managerToken = bearer(login(manager));
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            try {
                UUID ownField = field(owner.getId(), null);
                UUID otherField = field(other.getId(), null);
                UUID inactive = field(owner.getId(), Timestamp.from(clock.instant()));
                String edit = draft(customer);
                save(edit, customer, 0, Map.of("action", "EDIT_FIELD", "targetFieldId", otherField, "name", "Denied"))
                        .andExpect(status().isBadRequest());
                save(edit, customer, 0, Map.of("action", "EDIT_FIELD", "targetFieldId", inactive, "name", "Denied"))
                        .andExpect(status().isBadRequest());
                save(edit, customer, 0, Map.of("action", "EDIT_FIELD", "targetFieldId", ownField, "name", "Renamed"))
                        .andExpect(status().isOk());
                long editVersion = accept(edit, customer, managerToken, 1);
                execute(edit, managerToken, editVersion, 0)
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.field.field.name").value("Renamed"));

                String stop = draft(customer);
                save(
                                stop,
                                customer,
                                0,
                                Map.of(
                                        "action",
                                        "DEACTIVATE_FIELD",
                                        "targetFieldId",
                                        ownField,
                                        "deactivationReason",
                                        "No longer used"))
                        .andExpect(status().isOk());
                execute(stop, managerToken, accept(stop, customer, managerToken, 1), 1)
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.field.status").value("INACTIVE"));

                String stale = draft(customer);
                UUID disabledAfterDraft = field(owner.getId(), null);
                save(
                                stale,
                                customer,
                                0,
                                Map.of("action", "EDIT_FIELD", "targetFieldId", disabledAfterDraft, "name", "New"))
                        .andExpect(status().isOk());
                db.update("UPDATE fields SET deactivated_at = now() WHERE id = ?", disabledAfterDraft);
                action(stale, customer, 1, "SUBMIT").andExpect(status().isBadRequest());
            } catch (Exception e) {
                throw new AssertionError(e);
            } finally {
                tx.setRollbackOnly();
            }
        });
    }

    @Test
    void verifiesLandDocumentForAddingOrChangingAreaAndReturnsTheStoredMimeType() throws Exception {
        UserAccount owner = account("s7-document-owner", Role.CUSTOMER);
        String customer = bearer(login(owner));
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            try {
                String add = draft(customer);
                save(
                                add,
                                customer,
                                0,
                                Map.of(
                                        "action",
                                        "ADD_FIELD",
                                        "name",
                                        "Rice field",
                                        "address",
                                        "District 1",
                                        "declaredAreaM2",
                                        100))
                        .andExpect(status().isOk());
                action(add, customer, 1, "SUBMIT")
                        .andExpect(status().isBadRequest())
                        .andExpect(jsonPath("$.code").value("LAND_DOCUMENT_REQUIRED"));
                var png = java.util.Base64.getDecoder()
                        .decode(
                                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jR38AAAAASUVORK5CYII=");
                var uploaded = read(mvc.perform(post(path(add) + "/attachments")
                                .param("version", "1")
                                .param("fileName", "proof.png")
                                .header("Authorization", customer)
                                .contentType(MediaType.IMAGE_PNG)
                                .content(png))
                        .andExpect(status().isCreated())
                        .andReturn()
                        .getResponse()
                        .getContentAsString());
                mvc.perform(get(path(add) + "/attachments/" + uploaded.get("id").asString())
                                .header("Authorization", customer))
                        .andExpect(status().isOk())
                        .andExpect(content().contentType(MediaType.IMAGE_PNG));
                action(add, customer, 1, "SUBMIT")
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.status").value("SUBMITTED"));

                String edit = draft(customer);
                UUID existing = field(owner.getId(), null);
                save(
                                edit,
                                customer,
                                0,
                                Map.of("action", "EDIT_FIELD", "targetFieldId", existing, "declaredAreaM2", 200))
                        .andExpect(status().isOk());
                action(edit, customer, 1, "SUBMIT")
                        .andExpect(status().isBadRequest())
                        .andExpect(jsonPath("$.code").value("LAND_DOCUMENT_REQUIRED"));
            } catch (Exception e) {
                throw new AssertionError(e);
            } finally {
                tx.setRollbackOnly();
            }
        });
    }

    private UUID field(UUID customer, Timestamp deactivatedAt) {
        UUID id = UUID.randomUUID();
        db.update("""
                INSERT INTO fields (id, customer_id, name, boundary_source, declared_area_m2, area_source,
                    created_by, updated_by, created_at, updated_at, deactivated_at)
                VALUES (?, ?, 'Field', 'NONE', 100, 'MANUAL', ?, ?, now(), now(), ?)
                """, id, customer, admin.getId(), admin.getId(), deactivatedAt);
        return id;
    }

    private String draft(String customer) throws Exception {
        return read(send(post("/api/v1/tickets"), customer, Map.of("kind", "FIELD_REQUEST", "title", "S7"))
                        .andExpect(status().isCreated())
                        .andReturn()
                        .getResponse()
                        .getContentAsString())
                .get("id")
                .asString();
    }

    private ResultActions save(String ticket, String customer, long version, Map<String, ?> field) throws Exception {
        return send(put(path(ticket) + "/draft"), customer, Map.of("version", version, "title", "S7", "field", field));
    }

    private long accept(String id, String customer, String manager, long version) throws Exception {
        action(id, customer, version, "SUBMIT").andExpect(status().isOk());
        action(id, manager, version + 1, "START_REVIEW").andExpect(status().isOk());
        return read(action(id, manager, version + 2, "ACCEPT")
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString())
                .get("version")
                .asLong();
    }

    private ResultActions action(String id, String actor, long version, String action) throws Exception {
        return send(post(path(id) + "/actions"), actor, Map.of("version", version, "action", action));
    }

    private ResultActions execute(String id, String manager, long version, long fieldVersion) throws Exception {
        return send(
                post(path(id) + "/field-execution"), manager, Map.of("version", version, "fieldVersion", fieldVersion));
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
