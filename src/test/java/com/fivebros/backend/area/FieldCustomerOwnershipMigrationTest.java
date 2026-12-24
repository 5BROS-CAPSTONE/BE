package com.fivebros.backend.area;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import com.fivebros.backend.support.TestDatabase;

class FieldCustomerOwnershipMigrationTest {
    @Test
    void backfillsOnlyFieldsWithOneIdentifiableCustomer() {
        TestDatabase database = TestDatabase.create();
        var source = new SingleConnectionDataSource(database.url(), database.username(), database.password(), true);
        try {
            flyway(source, "20261222100000").migrate();
            var db = new JdbcTemplate(source);
            UUID one = customer(db, "one@example.test");
            UUID two = customer(db, "two@example.test");
            UUID singleFarm = farm(db, one, "Single owner");
            UUID sharedFarm = farm(db, one, "Shared");
            UUID unassignedFarm = farm(db, one, "Unassigned");
            assign(db, singleFarm, one);
            assign(db, sharedFarm, one);
            assign(db, sharedFarm, two);
            UUID singleField = field(db, singleFarm, one);
            UUID sharedField = field(db, sharedFarm, one);
            UUID unassignedField = field(db, unassignedFarm, one);
            UUID ticket = UUID.randomUUID();
            db.update("""
                    INSERT INTO tickets (id, code, title, created_by, status, created_at, updated_at, ticket_type,
                        source, customer_id)
                    VALUES (?, 'TEST-FARM-TICKET', 'Field request', ?, 'DRAFT', now(), now(), 'FIELD_REQUEST', 'CUSTOMER', ?)
                    """, ticket, one, one);
            db.update(
                    "INSERT INTO field_requests (ticket_id, farm_id, action) VALUES (?, ?, 'ADD')", ticket, singleFarm);

            assertThat(flyway(source, "20261224100000").migrate().migrationsExecuted)
                    .isEqualTo(1);
            assertThat(owner(db, singleField)).isEqualTo(one);
            assertThat(owner(db, sharedField)).isNull();
            assertThat(owner(db, unassignedField)).isNull();
            assertThat(db.queryForObject("SELECT farm_id FROM fields WHERE id = ?", UUID.class, sharedField))
                    .isEqualTo(sharedFarm);
            assertThat(flyway(source, "20261224120000").migrate().migrationsExecuted)
                    .isEqualTo(2);
            assertThat(owner(db, singleField)).isEqualTo(one);
            assertThat(owner(db, sharedField)).isNull();
            assertThat(owner(db, unassignedField)).isNull();
            assertThat(db.queryForObject("SELECT to_regclass('public.farms')::text", String.class))
                    .isNull();
            assertThat(db.queryForObject("SELECT to_regclass('public.farm_assignments')::text", String.class))
                    .isNull();
            assertThat(db.queryForList("SELECT id FROM app.archived_farms", UUID.class))
                    .containsExactlyInAnyOrder(singleFarm, sharedFarm, unassignedFarm);
            assertThat(db.queryForList(
                            "SELECT customer_id FROM app.archived_farm_assignments WHERE farm_id = ?",
                            UUID.class,
                            sharedFarm))
                    .containsExactlyInAnyOrder(one, two);
            assertThat(db.queryForObject(
                            "SELECT farm_id FROM app.archived_field_farms WHERE field_id = ?", UUID.class, sharedField))
                    .isEqualTo(sharedFarm);
            assertThat(db.queryForObject(
                            "SELECT farm_id FROM app.archived_field_request_farms WHERE ticket_id = ?",
                            UUID.class,
                            ticket))
                    .isEqualTo(singleFarm);
            assertThat(db.queryForObject("SELECT action FROM field_requests WHERE ticket_id = ?", String.class, ticket))
                    .isEqualTo("ADD");
            assertThatThrownBy(() -> db.update("UPDATE fields SET customer_id = NULL WHERE id = ?", singleField))
                    .isInstanceOf(DataIntegrityViolationException.class);
        } finally {
            source.destroy();
            database.drop();
        }
    }

    private UUID owner(JdbcTemplate db, UUID field) {
        return db.queryForObject("SELECT customer_id FROM fields WHERE id = ?", UUID.class, field);
    }

    private UUID customer(JdbcTemplate db, String email) {
        UUID id = UUID.randomUUID();
        db.update("""
                INSERT INTO user_accounts (id, email, full_name, password_hash, created_at, updated_at)
                VALUES (?, ?, 'Customer', 'test-only', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, id, email);
        db.update("INSERT INTO user_roles (user_id, role) VALUES (?, 'CUSTOMER')", id);
        db.update("""
                INSERT INTO customer_profiles (user_id, display_name, created_at)
                VALUES (?, 'Customer', CURRENT_TIMESTAMP)
                """, id);
        return id;
    }

    private UUID farm(JdbcTemplate db, UUID actor, String name) {
        UUID id = UUID.randomUUID();
        db.update("""
                INSERT INTO farms (id, name, created_by, updated_by, created_at, updated_at)
                VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, id, name, actor, actor);
        return id;
    }

    private void assign(JdbcTemplate db, UUID farm, UUID customer) {
        db.update("""
                INSERT INTO farm_assignments (id, farm_id, customer_id, assigned_by, assigned_at, reason)
                VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP, 'Legacy assignment')
                """, UUID.randomUUID(), farm, customer, customer);
    }

    private UUID field(JdbcTemplate db, UUID farm, UUID actor) {
        UUID id = UUID.randomUUID();
        db.update("""
                INSERT INTO fields (id, farm_id, name, boundary_source, declared_area_m2, area_source,
                    created_by, updated_by, created_at, updated_at)
                VALUES (?, ?, 'Field', 'NONE', 100, 'MANUAL', ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, id, farm, actor, actor);
        return id;
    }

    private Flyway flyway(SingleConnectionDataSource source, String target) {
        return Flyway.configure()
                .dataSource(source)
                .defaultSchema("app")
                .schemas("app")
                .locations("classpath:db/migration/common", "classpath:db/migration/postgresql")
                .sqlMigrationPrefix("")
                .sqlMigrationSeparator("_")
                .target(target)
                .load();
    }
}
