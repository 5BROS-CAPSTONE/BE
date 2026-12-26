package com.fivebros.backend.fleet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.DefaultTransactionDefinition;

import com.fivebros.backend.account.UserAccount;
import com.fivebros.backend.security.Role;
import com.fivebros.backend.support.ApiIntegrationTest;

/** File SoH gốc được giữ lại sau khi import và chỉ người xem được pin mới tải được. */
class SohImportFileIntegrationTest extends ApiIntegrationTest {
    private static final String IMPORT = "/api/v1/batteries/soh/import";

    @TempDir
    static Path temp;

    @Autowired
    FleetService fleet;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    PlatformTransactionManager transactions;

    private TransactionStatus fixtures;
    private String technician;

    @DynamicPropertySource
    static void storage(DynamicPropertyRegistry properties) {
        properties.add("S8_ATTACHMENT_DIRECTORY", () -> directory().toString());
    }

    @BeforeEach
    void start() throws Exception {
        fixtures = transactions.getTransaction(new DefaultTransactionDefinition());
        technician = bearer(login(users.saveAndFlush(new UserAccount(
                "soh-file-technician@example.test",
                "Technician",
                admin.getPasswordHash(),
                Set.of(Role.TECHNICIAN),
                clock.instant()))));
        createBattery();
    }

    @AfterEach
    void stop() throws IOException {
        if (!fixtures.isCompleted()) transactions.rollback(fixtures);
        if (Files.isRegularFile(directory())) Files.delete(directory());
    }

    @Test
    void theUploadedFileIsKeptAndDownloadedUnchangedByPeopleWhoMayReadBatteries() throws Exception {
        byte[] original = csv("90");
        UUID batch = UUID.fromString(read(upload(original)
                        .andExpect(status().isCreated())
                        .andReturn()
                        .getResponse()
                        .getContentAsString())
                .get("batchId")
                .asString());
        String path = "/api/v1/batteries/soh/imports/" + batch + "/file";

        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        mvc.perform(get(path).header("Authorization", bearer(login(operator)))).andExpect(status().isForbidden());
        mvc.perform(get(path).header("Authorization", technician))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith("text/csv"))
                .andExpect(header().string("Content-Disposition", "attachment; filename=soh-" + today() + ".csv"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(content().bytes(original));

        assertThat(storedFiles()).containsExactly("soh-" + batch + ".csv");
        transactions.rollback(fixtures);
        assertThat(storedFiles())
                .as("an import that is rolled back leaves no file")
                .isEmpty();
    }

    @Test
    void aRejectedImportStoresNothing() throws Exception {
        upload(csv("101")).andExpect(status().isBadRequest());
        assertThat(storedFiles()).isEmpty();
    }

    @Test
    void whenTheFileCannotBeStoredTheReadingsAreNotSavedEither() throws Exception {
        long before = readings();
        Files.deleteIfExists(directory());
        Files.writeString(directory(), "not a directory");
        upload(csv("90"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("ATTACHMENT_STORAGE_UNAVAILABLE"));
        assertThat(readings()).isEqualTo(before);
    }

    @Test
    void unknownImportsAndOldOnesThatOnlyHaveAHashHaveNoFile() throws Exception {
        UUID old = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO battery_import_batches (id, storage_key, imported_by, imported_at, status)
                VALUES (?, 'sha256:00', ?, ?, 'IMPORTED')
                """, old, admin.getId(), Timestamp.from(clock.instant()));
        for (UUID batch : List.of(old, UUID.randomUUID())) {
            mvc.perform(get("/api/v1/batteries/soh/imports/" + batch + "/file").header("Authorization", technician))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("SOH_IMPORT_FILE_NOT_FOUND"));
        }
    }

    private static Path directory() {
        return temp.resolve("files").toAbsolutePath();
    }

    private static List<String> storedFiles() throws IOException {
        if (!Files.isDirectory(directory())) return List.of();
        try (Stream<Path> files = Files.list(directory())) {
            return files.map(file -> file.getFileName().toString()).toList();
        }
    }

    private byte[] csv(String percent) {
        return (BatterySohImportFile.HEADER + "\nSOH-FILE," + percent + "," + today()).getBytes(StandardCharsets.UTF_8);
    }

    private ResultActions upload(byte[] bytes) throws Exception {
        return mvc.perform(multipart(IMPORT)
                .file(new MockMultipartFile("file", "soh.csv", "application/octet-stream", bytes))
                .header("Authorization", technician));
    }

    private long readings() {
        return jdbc.queryForObject("SELECT count(*) FROM battery_readings", Long.class);
    }

    private LocalDate today() {
        return LocalDate.ofInstant(clock.instant(), BatterySohService.BUSINESS_ZONE);
    }

    private void createBattery() throws Exception {
        var specs = new ProfileSpecifications(
                BigDecimal.valueOf(25),
                BigDecimal.valueOf(52),
                BigDecimal.valueOf(20),
                BigDecimal.valueOf(15),
                null,
                BigDecimal.valueOf(6),
                BigDecimal.ZERO,
                BigDecimal.valueOf(45),
                BigDecimal.TEN,
                BigDecimal.valueOf(14),
                null,
                null,
                1);
        UUID profile = fleet.createProfile(
                        admin.getId(),
                        new UavProfileRequest(
                                "DJI",
                                "SoH file",
                                specs,
                                List.of("SPRAYING"),
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null))
                .id();
        mvc.perform(post("/api/v1/batteries")
                        .header("Authorization", technician)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(Map.of(
                                "serial",
                                "SOH-FILE",
                                "uavProfileId",
                                profile,
                                "nominalCapacityAh",
                                15,
                                "initialSohPercent",
                                85,
                                "measuredOn",
                                today().minusDays(3)))))
                .andExpect(status().isCreated());
    }
}
