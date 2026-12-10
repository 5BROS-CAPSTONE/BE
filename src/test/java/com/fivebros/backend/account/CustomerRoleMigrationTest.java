package com.fivebros.backend.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import com.fivebros.backend.support.TestDatabase;

/** TECH-08: CUSTOMER thay ANALYST; tài khoản ANALYST cũ bị khoá chứ không bị xoá. */
class CustomerRoleMigrationTest {

    private static final String BEFORE = "20261210100001";
    private static final String AFTER = "20261210120000";

    @Test
    void disablesLegacyAnalystsAndOnlyAcceptsTheSixRolesFromTheAnalysis() {
        TestDatabase database = TestDatabase.create();
        SingleConnectionDataSource dataSource =
                new SingleConnectionDataSource(database.url(), database.username(), database.password(), true);
        try {
            flyway(dataSource, BEFORE).migrate();
            JdbcTemplate db = new JdbcTemplate(dataSource);
            UUID analyst = insertAccount(db, "analyst@example.test", "ANALYST");
            UUID operator = insertAccount(db, "operator@example.test", "OPERATOR");
            UUID analystSession = insertSession(db, analyst);
            UUID operatorSession = insertSession(db, operator);

            Flyway upgraded = flyway(dataSource, AFTER);
            assertThat(upgraded.migrate().migrationsExecuted).isEqualTo(1);

            assertThat(status(db, analyst)).isEqualTo("DISABLED");
            assertThat(db.queryForObject(
                            "SELECT COUNT(*) FROM public.user_roles WHERE user_id = ?", Integer.class, analyst))
                    .isZero();
            assertThat(revoked(db, analystSession)).isTrue();
            assertThat(db.queryForObject(
                            "SELECT password_hash FROM public.user_accounts WHERE id = ?", String.class, analyst))
                    .isEqualTo("test-only");

            assertThat(status(db, operator)).isEqualTo("ACTIVE");
            assertThat(revoked(db, operatorSession)).isFalse();

            assertThatThrownBy(() ->
                            db.update("INSERT INTO public.user_roles (user_id, role) VALUES (?, 'ANALYST')", analyst))
                    .isInstanceOf(DataIntegrityViolationException.class);
            db.update("INSERT INTO public.user_roles (user_id, role) VALUES (?, 'CUSTOMER')", analyst);
            assertThat(upgraded.migrate().migrationsExecuted).isZero();
        } finally {
            dataSource.destroy();
            database.drop();
        }
    }

    private UUID insertAccount(JdbcTemplate db, String email, String role) {
        UUID id = UUID.randomUUID();
        db.update("""
                INSERT INTO public.user_accounts (id, email, full_name, password_hash, created_at, updated_at)
                VALUES (?, ?, 'Legacy', 'test-only', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, id, email);
        db.update("INSERT INTO public.user_roles (user_id, role) VALUES (?, ?)", id, role);
        return id;
    }

    private UUID insertSession(JdbcTemplate db, UUID userId) {
        UUID id = UUID.randomUUID();
        db.update("""
                INSERT INTO public.auth_sessions (id, user_id, created_at, expires_at)
                VALUES (?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP + INTERVAL '30 minutes')
                """, id, userId);
        return id;
    }

    private String status(JdbcTemplate db, UUID id) {
        return db.queryForObject("SELECT status FROM public.user_accounts WHERE id = ?", String.class, id);
    }

    private boolean revoked(JdbcTemplate db, UUID sessionId) {
        return db.queryForObject(
                "SELECT revoked_at IS NOT NULL FROM public.auth_sessions WHERE id = ?", Boolean.class, sessionId);
    }

    private Flyway flyway(SingleConnectionDataSource dataSource, String target) {
        return Flyway.configure()
                .dataSource(dataSource)
                .defaultSchema("app")
                .schemas("app")
                .locations("classpath:db/migration/common", "classpath:db/migration/postgresql")
                .sqlMigrationPrefix("")
                .sqlMigrationSeparator("_")
                .target(target)
                .load();
    }
}
