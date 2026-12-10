package com.fivebros.backend.fleet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.util.UUID;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import com.fivebros.backend.support.TestDatabase;

class UavProfileMigrationTest {

    @Test
    void preservesExistingProfileAndCapabilitiesAndRejectsAVersionFromAnotherProfile() {
        TestDatabase database = TestDatabase.create();
        SingleConnectionDataSource dataSource =
                new SingleConnectionDataSource(database.url(), database.username(), database.password(), true);
        try {
            flyway(dataSource, "20261208100000").migrate();
            JdbcTemplate db = new JdbcTemplate(dataSource);
            UUID actorId = UUID.randomUUID();
            db.update("""
                    INSERT INTO public.user_accounts (id, email, full_name, password_hash, created_at, updated_at)
                    VALUES (?, 'expert@example.test', 'Expert', 'test-only', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                    """, actorId);
            UUID first = insertProfile(db, actorId, "Profile One");
            UUID second = insertProfile(db, actorId, "Profile Two");
            db.update("INSERT INTO public.uav_profile_capabilities VALUES (?, 'SPRAYING')", first);

            Flyway upgraded = flyway(dataSource, "20261210100001");
            assertThat(upgraded.migrate().migrationsExecuted).isEqualTo(4);
            upgraded.validate();

            assertThat(db.queryForObject(
                            "SELECT current_version_id FROM public.uav_profiles WHERE id = ?", UUID.class, first))
                    .isEqualTo(first);
            assertThat(db.queryForObject("""
                            SELECT max_wind_speed_mps FROM public.uav_profile_versions
                            WHERE uav_profile_id = ? AND version_no = 1
                            """, BigDecimal.class, first)).isEqualByComparingTo("8");
            assertThat(db.queryForObject(
                            "SELECT capability FROM public.uav_profile_capabilities WHERE uav_profile_version_id = ?",
                            String.class,
                            first))
                    .isEqualTo("SPRAYING");
            assertThatThrownBy(() -> db.update(
                            "UPDATE public.uav_profiles SET current_version_id = ? WHERE id = ?", first, second))
                    .isInstanceOf(DataIntegrityViolationException.class);
        } finally {
            dataSource.destroy();
            database.drop();
        }
    }

    private UUID insertProfile(JdbcTemplate db, UUID actorId, String name) {
        UUID profileId = UUID.randomUUID();
        db.update("""
                INSERT INTO public.uav_profiles
                    (id, manufacturer, model_name, identity_key, battery_count, max_wind_speed_mps,
                     data_status, created_by, updated_by, created_at, updated_at)
                VALUES (?, 'Test manufacturer', ?, ?, 1, 8, 'UNVERIFIED', ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, profileId, name, name, actorId, actorId);
        return profileId;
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
