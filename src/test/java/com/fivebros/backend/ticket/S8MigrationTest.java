package com.fivebros.backend.ticket;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import com.fivebros.backend.support.TestDatabase;

class S8MigrationTest {
    @Test
    void upgradesExistingTicketsAndKeepsTheirCodesAndAcceptanceHistory() {
        TestDatabase database = TestDatabase.create();
        SingleConnectionDataSource source =
                new SingleConnectionDataSource(database.url(), database.username(), database.password(), true);
        try {
            flyway(source, "20261210130001").migrate();
            JdbcTemplate db = new JdbcTemplate(source);
            UUID owner = UUID.randomUUID();
            UUID manager = UUID.randomUUID();
            for (UUID user : new UUID[] {owner, manager}) {
                db.update("""
                        INSERT INTO public.user_accounts
                            (id, email, full_name, password_hash, created_at, updated_at, status)
                        VALUES (?, ?, 'Test account', 'test-password-hash', now(), now(), 'ACTIVE')
                        """, user, user + "@example.test");
            }
            db.update("""
                    INSERT INTO public.customer_profiles (user_id, display_name, created_at)
                    VALUES (?, 'Customer', now())
                    """, owner);
            UUID waiting = UUID.randomUUID();
            UUID defined = UUID.randomUUID();
            db.update("""
                    INSERT INTO public.tickets (id, code, created_by, status, created_at, ticket_type, source,
                        customer_id, assigned_manager_id, accepted_at, updated_at)
                    VALUES (?, 'T-WAIT', ?, 'NEEDS_INFORMATION', now(), 'MISSION_REQUEST', 'CUSTOMER', ?, ?, NULL, now()),
                           (?, 'T-DEFINED', ?, 'DEFINED', now(), 'MISSION_REQUEST', 'CUSTOMER', ?, ?,
                            TIMESTAMPTZ '2026-12-10 09:00:00+00', now())
                    """, waiting, owner, owner, manager, defined, owner, owner, manager);
            Flyway upgraded = flyway(source, "20261214100000");
            assertThat(upgraded.migrate().migrationsExecuted).isEqualTo(1);
            upgraded.validate();
            assertThat(db.queryForMap("""
                    SELECT code, title, status, current_assignee_id FROM public.tickets WHERE id = ?
                    """, waiting))
                    .containsEntry("code", "T-WAIT")
                    .containsEntry("title", "T-WAIT")
                    .containsEntry("status", "NEEDS_INFO")
                    .containsEntry("current_assignee_id", owner);
            assertThat(db.queryForMap("""
                    SELECT status, current_assignee_id,
                        accepted_at = TIMESTAMPTZ '2026-12-10 09:00:00+00' AS acceptance_preserved
                    FROM public.tickets WHERE id = ?
                    """, defined))
                    .containsEntry("status", "IN_PROGRESS")
                    .containsEntry("current_assignee_id", manager)
                    .containsEntry("acceptance_preserved", true);
            db.update("UPDATE public.tickets SET status = 'RE_OPEN' WHERE id = ?", defined);
            assertThatThrownBy(() -> db.update("UPDATE public.tickets SET status = 'DEFINED' WHERE id = ?", defined))
                    .isInstanceOf(DataIntegrityViolationException.class);
            assertThatThrownBy(() -> db.update("UPDATE public.tickets SET title = '  ' WHERE id = ?", defined))
                    .isInstanceOf(DataIntegrityViolationException.class);
        } finally {
            source.destroy();
            database.drop();
        }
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
