package com.fivebros.backend.ticket;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.sql.Timestamp;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.fivebros.backend.account.UserAccount;
import com.fivebros.backend.security.Role;
import com.fivebros.backend.support.ApiIntegrationTest;

class FieldTicketExecutionIntegrationTest extends ApiIntegrationTest {
    @Autowired
    JdbcTemplate db;

    @Autowired
    PlatformTransactionManager transactions;

    @Test
    void assignedManagerExecutesEachAcceptedFieldActionAndResolvesSeparately() throws Exception {
        var manager = account("field-manager", Role.MANAGER);
        var other = account("field-other-manager", Role.MANAGER);
        var customer = account("field-customer", Role.CUSTOMER);
        String managerToken = bearer(login(manager));
        String otherToken = bearer(login(other));
        String customerToken = bearer(login(customer));
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            try {
                checkExecution(manager.getId(), customer.getId(), managerToken, otherToken, customerToken);
            } catch (Exception ex) {
                throw new AssertionError(ex);
            } finally {
                tx.setRollbackOnly();
            }
        });
    }

    private void checkExecution(
            UUID manager, UUID customer, String managerToken, String otherToken, String customerToken)
            throws Exception {
        var now = Timestamp.from(clock.instant());
        db.update("""
                INSERT INTO customer_profiles (user_id, display_name, created_at)
                VALUES (?, 'Customer', ?) ON CONFLICT DO NOTHING
                """, customer, now);

        UUID add = acceptedTicket(manager, customer, "ADD", null, "Rice", 15000);
        execute(add, otherToken, Map.of("version", 0)).andExpect(status().isForbidden());
        execute(add, customerToken, Map.of("version", 0)).andExpect(status().isForbidden());
        execute(add, managerToken, Map.of("version", 0)).andExpect(status().isConflict());
        var completed = Map.of("version", 0, "action", "RESOLVE", "content", "Rice", "outcome", "COMPLETED");
        action(add, managerToken, completed)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("RESOLVED"));
        assertThat(createdField(add)).isNull();
        action(add, managerToken, Map.of("version", 1, "action", "CLOSE")).andExpect(status().isForbidden());
        action(add, customerToken, Map.of("version", 1, "action", "REOPEN", "reason", "Change name"))
                .andExpect(status().isOk());
        assertThat(createdField(add)).isNull();
        action(add, managerToken, Map.of("version", 2, "action", "START_REWORK"))
                .andExpect(status().isOk());
        var revision = Map.of(
                "version",
                3,
                "field",
                Map.of("action", "ADD", "name", "Rice revised", "address", "Field address", "declaredAreaM2", 15000));
        send(add, "/field-proposal", otherToken, revision).andExpect(status().isForbidden());
        send(add, "/field-proposal", managerToken, revision).andExpect(status().isOk());
        assertThat(createdField(add)).isNull();
        action(
                        add,
                        managerToken,
                        Map.of("version", 4, "action", "RESOLVE", "content", "Revised", "outcome", "COMPLETED"))
                .andExpect(status().isOk());
        assertThat(createdField(add)).isNull();
        var close = Map.of("version", 5, "action", "CLOSE");
        action(add, customerToken, close)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CLOSED"));
        UUID field = createdField(add);
        assertThat(field).isNotNull();
        action(add, customerToken, close).andExpect(status().isConflict());
        assertThat(createdField(add)).isEqualTo(field);

        UUID edit = acceptedTicket(manager, customer, "UPDATE", field, "Rice updated", null);
        execute(edit, managerToken, Map.of("version", 0, "fieldVersion", 9)).andExpect(status().isConflict());
        execute(edit, managerToken, Map.of("version", 0, "fieldVersion", 0))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.field.field.name").value("Rice updated"));

        UUID deactivate = acceptedTicket(manager, customer, "DEACTIVATE", field, null, null);
        execute(deactivate, managerToken, Map.of("version", 0, "fieldVersion", 1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.field.status").value("INACTIVE"));
        assertThat(db.queryForList("""
                SELECT action_code FROM audit_events
                WHERE ticket_id IN (?, ?, ?) AND entity_type = 'FIELD' AND entity_key = ?
                """, String.class, add, edit, deactivate, field.toString()))
                .containsExactlyInAnyOrder("CREATE", "UPDATE", "DEACTIVATE_FIELD");
    }

    private UUID createdField(UUID ticket) {
        return db.queryForObject("SELECT created_field_id FROM field_requests WHERE ticket_id = ?", UUID.class, ticket);
    }

    private UUID acceptedTicket(UUID manager, UUID customer, String action, UUID field, String name, Integer area) {
        UUID id = UUID.randomUUID();
        Timestamp now = Timestamp.from(clock.instant().minusSeconds(1));
        db.update("""
                INSERT INTO tickets (id, code, title, created_by, status, created_at, updated_at, ticket_type,
                    source, customer_id, assigned_manager_id, current_assignee_id, accepted_by, accepted_at)
                VALUES (?, ?, 'Field ticket', ?, 'IN_PROGRESS', ?, ?, 'FIELD_REQUEST', 'CUSTOMER', ?, ?, ?, ?, ?)
                """, id, "TKT-" + id, customer, now, now, customer, manager, manager, manager, now);
        db.update(
                """
                INSERT INTO field_requests (ticket_id, action, target_field_id, proposed_name,
                    proposed_address, proposed_area_m2, deactivation_reason)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """,
                id,
                action,
                field,
                name,
                "Field address",
                area,
                "DEACTIVATE".equals(action) ? "No longer in use" : null);
        return id;
    }

    private ResultActions execute(UUID id, String token, Map<String, ?> payload) throws Exception {
        return send(id, "/field-execution", token, payload);
    }

    private ResultActions action(UUID id, String token, Map<String, ?> payload) throws Exception {
        return send(id, "/actions", token, payload);
    }

    private ResultActions send(UUID id, String suffix, String token, Map<String, ?> payload) throws Exception {
        return mvc.perform(post("/api/v1/tickets/" + id + suffix)
                .header("Authorization", token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(payload)));
    }

    private UserAccount account(String name, Role role) {
        return users.saveAndFlush(
                new UserAccount(name + "@example.test", name, admin.getPasswordHash(), Set.of(role), clock.instant()));
    }
}
