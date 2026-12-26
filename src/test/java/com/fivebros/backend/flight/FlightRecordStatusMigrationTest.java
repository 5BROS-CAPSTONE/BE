package com.fivebros.backend.flight;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import com.fivebros.backend.support.TestDatabase;

class FlightRecordStatusMigrationTest {
    @Test
    void oldAssessedAndApprovedFlightsBecomePlannedAndOnlyFiveStatusesRemain() {
        TestDatabase database = TestDatabase.create();
        SingleConnectionDataSource source =
                new SingleConnectionDataSource(database.url(), database.username(), database.password(), true);
        try {
            flyway(source, "20261224130000").migrate();
            JdbcTemplate db = new JdbcTemplate(source);
            UUID id = UUID.randomUUID();
            db.update("""
                    INSERT INTO public.user_accounts
                        (id, email, full_name, password_hash, created_at, updated_at, status)
                    VALUES (?, 'owner@example.test', 'Owner', 'test-password-hash', now(), now(), 'ACTIVE')
                    """, id);
            db.update("""
                    INSERT INTO public.customer_profiles (user_id, display_name, created_at)
                    VALUES (?, 'Customer', now())
                    """, id);
            db.update("""
                    INSERT INTO public.tickets (id, code, title, created_by, status, created_at, ticket_type, source,
                        customer_id, current_assignee_id, updated_at)
                    VALUES (?, 'T-1', 'Ticket', ?, 'DRAFT', now(), 'MISSION_REQUEST', 'CUSTOMER', ?, ?, now())
                    """, id, id, id, id);
            String[] before = {"PLANNED", "ASSESSED", "APPROVED", "IN_FLIGHT", "COMPLETED", "ABORTED", "CANCELLED"};
            for (int i = 0; i < before.length; i++) {
                db.update("""
                        INSERT INTO public.flight_records (id, ticket_id, attempt_no, status, created_at, created_by)
                        VALUES (?, ?, ?, ?, now(), ?)
                        """, UUID.randomUUID(), id, i + 1, before[i], id);
            }

            Flyway upgraded = flyway(source, "20261224140000");
            assertThat(upgraded.migrate().migrationsExecuted).isEqualTo(1);
            upgraded.validate();

            assertThat(db.queryForList("SELECT status FROM public.flight_records ORDER BY attempt_no", String.class))
                    .containsExactly("PLANNED", "PLANNED", "PLANNED", "IN_FLIGHT", "COMPLETED", "ABORTED", "CANCELLED");
            assertThatThrownBy(() ->
                            db.update("UPDATE public.flight_records SET status = 'ASSESSED' WHERE attempt_no = 1"))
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
