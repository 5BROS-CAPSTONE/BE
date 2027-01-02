package com.fivebros.backend.fleet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.time.LocalDate;
import java.util.*;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;

import com.fivebros.backend.account.UserAccount;
import com.fivebros.backend.security.Role;
import com.fivebros.backend.support.ApiIntegrationTest;

class FleetIntegrationTest extends ApiIntegrationTest {
    @Autowired
    UavProfileRepository profiles;

    @Autowired
    DroneRepository drones;

    @Autowired
    JdbcTemplate jdbc;

    @AfterEach
    void cleanFleet() {
        jdbc.update("DELETE FROM drone_status_events");
        jdbc.update("DELETE FROM drone_maintenance_parts");
        jdbc.update("DELETE FROM drone_maintenance_periods");
        jdbc.update("DELETE FROM drone_battery_installations");
        jdbc.update("DELETE FROM battery_readings");
        jdbc.update("DELETE FROM batteries");
        drones.deleteAllInBatch();
        jdbc.update("UPDATE public.uav_profiles SET current_version_id = NULL");
        profiles.deleteAll();
    }

    @Test
    void technicianCreatesSharedProfileAndRegistersAndUpdatesPhysicalDrones() throws Exception {
        UserAccount technician = actor(Role.TECHNICIAN);
        String techToken = login(technician);
        JsonNode profile = createProfile(techToken, profile("Agras T25"));
        String profileId = profile.get("id").asString();
        assertThat(profile.get("createdBy").asString())
                .isEqualTo(technician.getId().toString());
        assertThat(profile.get("manufacturer").asString()).isEqualTo("DJI");
        assertThat(profile.get("specifications").get("batteryCapacityAh").asDouble())
                .isEqualTo(15.5);
        assertThat(profile.get("specifications").get("batteryEnergyWh").asDouble())
                .isEqualTo(809);
        assertThat(profile.get("capabilities").get(0).asString()).isEqualTo("SPRAYING");
        assertThat(profile.get("dataStatus").asString()).isEqualTo("UNVERIFIED");

        JsonNode first = createDrone(techToken, " T25-001 ", " Drone 1 ", profileId);
        JsonNode second = createDrone(techToken, "T25-002", "Drone 2", profileId);
        String firstId = first.get("id").asString();
        assertThat(first.get("serial").asString()).isEqualTo("T25-001");
        assertThat(first.get("name").asString()).isEqualTo("Drone 1");
        assertThat(first.get("createdBy").asString())
                .isEqualTo(technician.getId().toString());
        assertThat(second.get("uavProfile").get("id").asString()).isEqualTo(profileId);
        assertThat(first.get("batteryInstallation").get("integrated").asBoolean())
                .isTrue();
        assertThat(first.get("batteryInstallation").get("batteryIds").size()).isZero();

        Map<String, Object> updatedProfile = profile("Agras T25");
        updatedProfile.put("changeReason", "Updated datasheet");
        updatedProfile.put("version", 0);
        putBody(techToken, "/uav-profiles/" + profileId, updatedProfile)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(1));
        getBody(techToken, "/drones/" + firstId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.uavProfile.versionNo").value(2));
        getBody(techToken, "/drones/" + second.get("id").asString())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.uavProfile.versionNo").value(2));

        getBody(techToken, "/uav-profiles/" + profileId + "/versions/1")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.createdByName").isNotEmpty())
                .andExpect(jsonPath("$.current").value(false));
        getBody(techToken, "/uav-profiles/" + profileId + "/versions/2")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.changeReason").value("Updated datasheet"));
        JsonNode newProfile = createProfile(techToken, profile("Agras T50"));
        putBody(
                        techToken,
                        "/drones/" + firstId,
                        Map.of(
                                "serial",
                                "T25-001",
                                "name",
                                "Renamed",
                                "uavProfileId",
                                newProfile.get("id").asString(),
                                "version",
                                0))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.uavProfile.modelName").value("Agras T50"));
        assertThat(profiles.count()).isEqualTo(2);
        assertThat(drones.count()).isEqualTo(2);
    }

    @Test
    void recordsTheProfileCreatorWithoutAcceptingAnApprovalFromTheClient() throws Exception {
        UserAccount technician = actor(Role.TECHNICIAN);
        String techToken = login(technician);
        UserAccount expert = actor(Role.EXPERT);
        String expertToken = login(expert);
        var request = profile("Agras S1 profile creator");
        request.put("dataStatus", "VERIFIED");
        request.put("sourceRecordedBy", "Client supplied reviewer");

        JsonNode profile = createProfile(techToken, request);
        String profileId = profile.get("id").asString();
        String creator = technician.getId().toString();
        assertThat(profile.get("createdBy").asString()).isEqualTo(creator);
        assertThat(profile.get("dataStatus").asString()).isEqualTo("UNVERIFIED");
        assertThat(profile.get("sourceRecordedBy").isNull()).isTrue();

        JsonNode drone = createDrone(techToken, "S1-CREATOR", "S1 drone", profileId);
        assertThat(drone.get("createdBy").asString()).isEqualTo(creator);
        assertThat(drone.get("uavProfile").get("createdBy").asString()).isEqualTo(creator);

        request.put("version", 0);
        putBody(expertToken, "/uav-profiles/" + profileId, request)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dataStatus").value("UNVERIFIED"))
                .andExpect(jsonPath("$.createdBy").value(creator));
        getBody(techToken, "/uav-profiles/" + profileId + "/versions/2")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.createdBy").value(expert.getId().toString()))
                .andExpect(jsonPath("$.sourceRecordedBy").isEmpty());
    }

    @Test
    void missingDatasheetValuesStayNullAndOptionalMetadataCanBeCleared() throws Exception {
        String token = login(actor(Role.TECHNICIAN));
        Map<String, Object> payload = profile("Agras T55");
        var specifications = specifications(payload);
        specifications.remove("batteryEnergyWh");
        specifications.put("minOperatingTemperatureC", -10);
        payload.put("specifications", specifications);
        payload.put("dataStatus", "DATASHEET_INCOMPLETE");
        JsonNode profile = createProfile(token, payload);
        String id = profile.get("id").asString();
        getBody(token, "/uav-profiles/" + id)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.specifications.emptyWeightKg").value(25.4))
                .andExpect(jsonPath("$.specifications.batteryEnergyWh").isEmpty())
                .andExpect(jsonPath("$.specifications.maxFlightTimeMinutes").value(14.5))
                .andExpect(jsonPath("$.specifications.minOperatingTemperatureC").value(-10))
                .andExpect(jsonPath("$.dataStatus").value("DATASHEET_INCOMPLETE"));
        payload.put("version", 0);
        payload.remove("sourceUrl");
        payload.remove("notes");
        putBody(token, "/uav-profiles/" + id, payload)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sourceUrl").isEmpty())
                .andExpect(jsonPath("$.notes").isEmpty());
    }

    @Test
    void validatesUnitsRangesCapabilitiesAndSourceWithoutCreatingInvalidProfiles() throws Exception {
        String token = login(actor(Role.TECHNICIAN));
        List<Map<String, Object>> invalidSpecs = List.of(
                Map.of("batteryCount", 0),
                Map.of("batteryCount", 1, "batteryCapacityAh", -1),
                Map.of("batteryCount", 1, "batteryEnergyWh", 0),
                Map.of("batteryCount", 1, "maxSpeedMps", 0),
                Map.of("batteryCount", 1, "maxFlightTimeMinutes", -2),
                Map.of("batteryCount", 1, "maxWindSpeedMps", -1),
                Map.of("batteryCount", 1, "minOperatingTemperatureC", 40, "maxOperatingTemperatureC", 0),
                Map.of("batteryCount", 1, "minOperatingTemperatureC", -274),
                Map.of("batteryCount", 1, "emptyWeightKg", 100, "maxTakeoffWeightKg", 50),
                Map.of("batteryCount", 1, "maxPayloadKg", 60, "maxTakeoffWeightKg", 50),
                Map.of("batteryCount", 1, "batteryEnergyWh", 1.1234567),
                Map.of("batteryCount", 1, "batteryCapacityAh", "NaN"),
                Map.of("batteryCount", 1, "emptyWeightKg", "1000000000000"),
                Map.of("maxPayloadKg", 20));
        for (Map<String, Object> specs : invalidSpecs) {
            Map<String, Object> request = profile("Invalid");
            var merged = specifications(request);
            merged.putAll(specs);
            if (!specs.containsKey("batteryCount")) merged.remove("batteryCount");
            request.put("specifications", merged);
            postBody(token, "/uav-profiles", request).andExpect(status().isBadRequest());
        }
        Map<String, Object> missing = profile("Missing");
        var missingSpecs = specifications(missing);
        missingSpecs.remove("emptyWeightKg");
        missing.put("specifications", missingSpecs);
        postBody(token, "/uav-profiles", missing).andExpect(status().isBadRequest());
        for (Map.Entry<String, Object> invalid : List.<Map.Entry<String, Object>>of(
                Map.entry("manufacturer", " "),
                Map.entry("modelName", " "),
                Map.entry("sourceUrl", "javascript:alert(1)"),
                Map.entry("sourceUrl", "https://"),
                Map.entry("capabilities", List.of("spraying", "SPRAYING")),
                Map.entry("capabilities", List.of(" ")),
                Map.entry("capabilities", List.of()),
                Map.entry("sourceAccessedOn", LocalDate.now(clock).plusDays(1).toString()),
                Map.entry("dataStatus", "UNKNOWN"))) {
            Map<String, Object> request = profile("Invalid");
            request.put(invalid.getKey(), invalid.getValue());
            postBody(token, "/uav-profiles", request).andExpect(status().isBadRequest());
        }
        assertThat(profiles.count()).isZero();
    }

    @Test
    void duplicateProfileIdentityAndSerialAreRejectedIgnoringCaseAndOuterWhitespace() throws Exception {
        String token = login(actor(Role.TECHNICIAN));
        String profileId = createProfile(token, profile("Agras T25")).get("id").asString();
        Map<String, Object> duplicate = profile(" agras t25 ");
        duplicate.put("manufacturer", "dji");
        postBody(token, "/uav-profiles", duplicate)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("UAV_PROFILE_EXISTS"));
        String droneId =
                createDrone(token, "T25-001", "First", profileId).get("id").asString();
        postBody(token, "/drones", Map.of("serial", " t25-001 ", "name", "Duplicate", "uavProfileId", profileId))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DRONE_SERIAL_EXISTS"));
        String otherId =
                createDrone(token, "T25-002", "Second", profileId).get("id").asString();
        putBody(
                        token,
                        "/drones/" + otherId,
                        Map.of("serial", "t25-001", "name", "Duplicate", "uavProfileId", profileId, "version", 0))
                .andExpect(status().isConflict());
        getBody(token, "/drones/" + droneId).andExpect(jsonPath("$.name").value("First"));
        getBody(token, "/drones/" + otherId).andExpect(jsonPath("$.serial").value("T25-002"));
    }

    @Test
    void listSupportsCombinedFiltersAndPaginationAndTreatsSearchWildcardsLiterally() throws Exception {
        String token = login(actor(Role.TECHNICIAN));
        String p1 = createProfile(token, profile("Agras T25")).get("id").asString();
        String p2 = createProfile(token, profile("Agras T50")).get("id").asString();
        String alphaId = createDrone(token, "A-1", "Field Alpha", p1).get("id").asString();
        String unavailableId =
                createDrone(token, "A-2", "Field Beta", p1).get("id").asString();
        createDrone(token, "B-1", "Field Gamma", p2);
        installBattery(alphaId, p1);
        postBody(token, "/drones/" + alphaId + "/available", Map.of("version", 0))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/drones")
                        .header("Authorization", bearer(token))
                        .param("search", "FIELD")
                        .param("uavProfileId", p1)
                        .param("status", "AVAILABLE"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.items[0].serial").value("A-1"));
        mvc.perform(get("/api/v1/drones")
                        .header("Authorization", bearer(token))
                        .param("size", "1")
                        .param("page", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.totalElements").value(3))
                .andExpect(jsonPath("$.totalPages").value(3));
        mvc.perform(get("/api/v1/uav-profiles")
                        .header("Authorization", bearer(token))
                        .param("search", "dji"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(2));
        mvc.perform(get("/api/v1/drones").header("Authorization", bearer(token)).param("search", "%"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(0));
        mvc.perform(get("/api/v1/drones")
                        .header("Authorization", bearer(token))
                        .param("status", "UNAVAILABLE")
                        .param("uavProfileId", p1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(unavailableId));
    }

    @Test
    void staleVersionsDoNotOverwriteProfileOrDroneAndMissingVersionsAreRejected() throws Exception {
        String token = login(actor(Role.TECHNICIAN));
        String profileId = createProfile(token, profile("Agras T25")).get("id").asString();
        Map<String, Object> updated = profile("Agras T25");
        updated.put("version", 0);
        putBody(token, "/uav-profiles/" + profileId, updated).andExpect(status().isOk());
        putBody(token, "/uav-profiles/" + profileId, updated)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));
        putBody(token, "/uav-profiles/" + profileId, profile("Missing version"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VERSION_REQUIRED"));
        String droneId =
                createDrone(token, "T25-001", "Initial", profileId).get("id").asString();
        Map<String, Object> drone =
                Map.of("serial", "T25-001", "name", "New drone name", "uavProfileId", profileId, "version", 0);
        putBody(token, "/drones/" + droneId, drone).andExpect(status().isOk());
        putBody(token, "/drones/" + droneId, drone).andExpect(status().isConflict());
        putBody(token, "/drones/" + droneId, Map.of("serial", "T25-001", "name", "Missing", "uavProfileId", profileId))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VERSION_REQUIRED"));
        getBody(token, "/drones/" + droneId).andExpect(jsonPath("$.name").value("New drone name"));
    }

    @Test
    void rejectsMissingReferencesInvalidFiltersAndLifecycleEdits() throws Exception {
        String token = login(actor(Role.TECHNICIAN));
        String missing = UUID.randomUUID().toString();
        postBody(token, "/drones", Map.of("serial", "X", "name", "X", "uavProfileId", missing))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("UAV_PROFILE_NOT_FOUND"));
        getBody(token, "/drones/" + missing).andExpect(status().isNotFound());
        getBody(token, "/uav-profiles/" + missing).andExpect(status().isNotFound());
        for (String path : List.of(
                "/drones?size=101",
                "/drones?page=-1",
                "/drones?status=INVALID",
                "/drones?uavProfileId=bad",
                "/uav-profiles?size=0",
                "/drones/bad")) {
            getBody(token, path).andExpect(status().isBadRequest());
        }
        String profileId = createProfile(token, profile("Agras T25")).get("id").asString();
        String droneId =
                createDrone(token, "T25-001", "Initial", profileId).get("id").asString();
        String replacement =
                createProfile(token, profile("Replacement")).get("id").asString();
        for (DroneStatus lifecycle : List.of(DroneStatus.IN_MISSION, DroneStatus.RETIRED)) {
            Drone drone = drones.findById(UUID.fromString(droneId)).orElseThrow();
            drone.status = lifecycle;
            Drone saved = drones.saveAndFlush(drone);
            putBody(
                            token,
                            "/drones/" + droneId,
                            Map.of(
                                    "serial",
                                    "T25-001",
                                    "name",
                                    "Changed",
                                    "uavProfileId",
                                    replacement,
                                    "version",
                                    saved.version))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("DRONE_NOT_EDITABLE"));
        }
    }

    @ParameterizedTest
    @EnumSource(Role.class)
    void enforcesRolePermissionsForEveryFleetEndpoint(Role role) throws Exception {
        String techToken = login(actor(Role.TECHNICIAN));
        JsonNode profile = createProfile(techToken, profile("Agras T25"));
        String profileId = profile.get("id").asString();
        String droneId = createDrone(techToken, "Initial", "Initial", profileId)
                .get("id")
                .asString();
        String token =
                switch (role) {
                    case ADMIN -> login(admin);
                    case OPERATOR -> login(operator);
                    case TECHNICIAN -> techToken;
                    default -> login(actor(role));
                };
        boolean profileRead =
                Set.of(Role.ADMIN, Role.EXPERT, Role.MANAGER, Role.TECHNICIAN).contains(role);
        boolean profileWrite = Set.of(Role.EXPERT, Role.TECHNICIAN).contains(role);
        boolean droneRead = Set.of(Role.ADMIN, Role.MANAGER, Role.TECHNICIAN).contains(role);
        boolean droneWrite = role == Role.TECHNICIAN;
        boolean batteryRead = Set.of(Role.ADMIN, Role.TECHNICIAN).contains(role);
        for (String path : List.of("/uav-profiles", "/uav-profiles/" + profileId)) {
            getBody(token, path).andExpect(profileRead ? status().isOk() : status().isForbidden());
        }
        for (String path : List.of("/drones", "/drones/" + droneId)) {
            getBody(token, path).andExpect(droneRead ? status().isOk() : status().isForbidden());
        }
        postBody(token, "/uav-profiles", profile("Another"))
                .andExpect(profileWrite ? status().isCreated() : status().isForbidden());
        Map<String, Object> update = profile("Agras T25");
        update.put("version", 0);
        putBody(token, "/uav-profiles/" + profileId, update)
                .andExpect(profileWrite ? status().isOk() : status().isForbidden());
        postBody(token, "/drones", Map.of("serial", "Another", "name", "Another", "uavProfileId", profileId))
                .andExpect(droneWrite ? status().isCreated() : status().isForbidden());
        putBody(
                        token,
                        "/drones/" + droneId,
                        Map.of("serial", "Initial", "name", "Updated", "uavProfileId", profileId, "version", 0))
                .andExpect(droneWrite ? status().isOk() : status().isForbidden());
        for (String path : List.of("/batteries", "/drones/" + droneId + "/batteries")) {
            getBody(token, path).andExpect(batteryRead ? status().isOk() : status().isForbidden());
        }
        postBody(
                        token,
                        "/batteries",
                        Map.of(
                                "serial",
                                "Role matrix",
                                "uavProfileId",
                                profileId,
                                "nominalCapacityAh",
                                30,
                                "initialSohPercent",
                                100,
                                "measuredOn",
                                LocalDate.now(clock).minusDays(1).toString()))
                .andExpect(droneWrite ? status().isCreated() : status().isForbidden());
        if (!droneWrite) {
            String battery = "/batteries/" + UUID.randomUUID();
            postBody(token, battery + "/retire", Map.of("version", 0)).andExpect(status().isForbidden());
            postBody(token, "/drones/" + droneId + "/retire", Map.of("version", 0))
                    .andExpect(status().isForbidden());
        }
        if (!profileWrite) {
            postBody(token, "/uav-profiles/" + profileId + "/retire", Map.of("version", 0, "reason", "Role matrix"))
                    .andExpect(status().isForbidden());
        }
    }

    @Test
    void fleetEndpointsRequireAuthenticationAndAreDocumentedInOpenApi() throws Exception {
        mvc.perform(get("/api/v1/drones")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/uav-profiles")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/drones")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/api/v1/uav-profiles'].post").exists())
                .andExpect(jsonPath("$.paths['/api/v1/drones'].get").exists())
                .andExpect(jsonPath("$.paths['/api/v1/drones/{id}'].put").exists())
                .andExpect(jsonPath("$.paths['/api/v1/drones/{id}/available'].post")
                        .exists())
                .andExpect(jsonPath("$.paths['/api/v1/drones/{id}/reopen']").doesNotExist())
                .andExpect(jsonPath("$.components.schemas.ProfileSpecifications.properties.batteryEnergyWh")
                        .exists())
                .andExpect(jsonPath("$.components.schemas.Jwt").doesNotExist());
    }

    @Test
    void managesAvailabilityAndMaintenanceWithBatteryAndHistoryChecks() throws Exception {
        String technician = login(actor(Role.TECHNICIAN));
        String manager = login(actor(Role.MANAGER));
        String profileId =
                createProfile(technician, profile("Agras S1")).get("id").asString();
        String id = createDrone(technician, "S1-DRONE", "S1 drone", profileId)
                .get("id")
                .asString();
        String drone = "/drones/" + id;
        getBody(manager, drone + "/lifecycle")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.history[0].changedByName").isNotEmpty())
                .andExpect(jsonPath("$.history[0].previousStatus").value("CREATED"))
                .andExpect(jsonPath("$.history[0].reasonCode").value("NO_BATTERIES"));
        postBody(technician, drone + "/available", Map.of("version", 0))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DRONE_BATTERIES_INCOMPLETE"));
        var first = read(postBody(
                        technician,
                        drone + "/maintenance",
                        Map.of(
                                "description",
                                "Inspect battery slots",
                                "startedOn",
                                LocalDate.now(clock).toString()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.recordedAt").isNotEmpty())
                .andReturn()
                .getResponse()
                .getContentAsString());
        getBody(manager, drone + "/lifecycle")
                .andExpect(jsonPath("$.unavailableReasonCode").value("MAINTENANCE"));
        getBody(manager, drone + "/lifecycle")
                .andExpect(jsonPath("$.history[0].reasonCode").value("MAINTENANCE"));
        postBody(
                        technician,
                        drone + "/maintenance/" + first.get("id").asString() + "/close",
                        Map.of(
                                "result",
                                "COMPLETED",
                                "endedOn",
                                LocalDate.now(clock).toString()))
                .andExpect(status().isOk());
        installBattery(id, profileId);
        postBody(technician, drone + "/available", Map.of("version", 2))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("AVAILABLE"));
        postBody(technician, drone + "/unavailable", Map.of("version", 3)).andExpect(status().isBadRequest());
        String day = LocalDate.now(clock).toString();
        var start = Map.of("description", "Inspect the frame", "startedOn", day);
        postBody(manager, drone + "/maintenance", start).andExpect(status().isForbidden());
        mvc.perform(post("/api/v1" + drone + "/maintenance")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(start)))
                .andExpect(status().isUnauthorized());
        var opened = read(postBody(technician, drone + "/maintenance", start)
                .andExpect(jsonPath("$.openedByName").isNotEmpty())
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("OPEN"))
                .andReturn()
                .getResponse()
                .getContentAsString());
        String maintenance = drone + "/maintenance/" + opened.get("id").asString();
        postBody(technician, drone + "/maintenance", start).andExpect(status().isConflict());
        postBody(technician, drone + "/available", Map.of("version", 4)).andExpect(status().isConflict());
        postBody(
                        technician,
                        maintenance + "/close",
                        Map.of(
                                "result",
                                "COMPLETED",
                                "endedOn",
                                LocalDate.now(clock).plusDays(1).toString()))
                .andExpect(status().isBadRequest());
        postBody(technician, maintenance + "/close", Map.of("result", "INCOMPLETE", "endedOn", day))
                .andExpect(status().isBadRequest());
        var close = Map.of(
                "result", "COMPLETED", "endedOn", day, "parts", List.of(Map.of("name", "Frame mount", "quantity", 2)));
        postBody(technician, maintenance + "/close", close)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.installedBatteryCountAtClose").value(1))
                .andExpect(jsonPath("$.parts[0].quantity").value(2));
        postBody(technician, maintenance + "/close", close).andExpect(status().isConflict());
        getBody(manager, maintenance)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED"));
        getBody(manager, drone).andExpect(jsonPath("$.status").value("AVAILABLE"));
        postBody(technician, "/uav-profiles/" + profileId + "/retire", Map.of("version", 0))
                .andExpect(status().isConflict());
        postBody(technician, drone + "/retire", Map.of("version", 5))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("RETIRED"))
                .andExpect(jsonPath("$.batteryInstallation.batteryIds.length()").value(0));
        postBody(technician, "/uav-profiles/" + profileId + "/retire", Map.of("version", 0))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.active").value(false));
        postBody(technician, "/drones", Map.of("serial", "S1-NEXT", "name", "Next", "uavProfileId", profileId))
                .andExpect(status().isConflict());
    }

    private void installBattery(String drone, String profile) {
        UUID battery = UUID.randomUUID();
        var actor = admin.getId();
        var now = java.sql.Timestamp.from(clock.instant());
        jdbc.update(
                """
                INSERT INTO batteries (id, serial_number, nominal_capacity_ah, uav_profile_id,
                    first_used_on, created_by, created_at, updated_by, updated_at)
                VALUES (?, ?, 15.5, ?, ?, ?, ?, ?, ?)
                """,
                battery,
                battery.toString(),
                UUID.fromString(profile),
                LocalDate.now(clock),
                actor,
                now,
                actor,
                now);
        jdbc.update("""
                INSERT INTO drone_battery_installations (id, drone_id, battery_id, slot_no, installed_at, installed_by)
                VALUES (?, ?, ?, 1, ?, ?)
                """, UUID.randomUUID(), UUID.fromString(drone), battery, now, actor);
    }

    private Map<String, Object> specifications(Map<String, Object> request) {
        var output = new LinkedHashMap<String, Object>();
        ((Map<?, ?>) request.get("specifications")).forEach((key, value) -> output.put(key.toString(), value));
        return output;
    }

    private UserAccount actor(Role role) {
        return users.saveAndFlush(new UserAccount(
                role.name().toLowerCase() + "@fleet.test",
                role.label(),
                admin.getPasswordHash(),
                Set.of(role),
                clock.instant()));
    }

    private Map<String, Object> profile(String model) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("manufacturer", " DJI ");
        payload.put("modelName", model);
        payload.put(
                "specifications",
                Map.ofEntries(
                        Map.entry("emptyWeightKg", 25.4),
                        Map.entry("maxTakeoffWeightKg", 52),
                        Map.entry("maxPayloadKg", 20),
                        Map.entry("batteryCapacityAh", 15.5),
                        Map.entry("batteryEnergyWh", 809),
                        Map.entry("batteryCount", 1),
                        Map.entry("maxWindSpeedMps", 6),
                        Map.entry("minOperatingTemperatureC", 0),
                        Map.entry("maxOperatingTemperatureC", 45),
                        Map.entry("maxSpeedMps", 10),
                        Map.entry("maxFlightTimeMinutes", 14.5)));
        payload.put("capabilities", List.of("spraying"));
        payload.put("sourceUrl", "https://ag.dji.com/t25/downloads");
        payload.put("notes", "MTOW/tải khi phun; thời gian bay treo không tải (32 kg), gió < 3 m/s, 25 °C.");
        return payload;
    }

    private JsonNode createProfile(String token, Map<String, Object> payload) throws Exception {
        return read(postBody(token, "/uav-profiles", payload)
                .andExpect(status().isCreated())
                .andExpect(header().exists("Location"))
                .andReturn()
                .getResponse()
                .getContentAsString());
    }

    private JsonNode createDrone(String token, String serial, String name, String profileId) throws Exception {
        return read(postBody(token, "/drones", Map.of("serial", serial, "name", name, "uavProfileId", profileId))
                .andExpect(status().isCreated())
                .andExpect(header().exists("Location"))
                .andExpect(jsonPath("$.status").value("UNAVAILABLE"))
                .andReturn()
                .getResponse()
                .getContentAsString());
    }

    private ResultActions getBody(String token, String path) throws Exception {
        return mvc.perform(get("/api/v1" + path).header("Authorization", bearer(token)));
    }

    private ResultActions postBody(String token, String path, Object payload) throws Exception {
        return mvc.perform(post("/api/v1" + path)
                .header("Authorization", bearer(token))
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(payload)));
    }

    private ResultActions putBody(String token, String path, Object payload) throws Exception {
        return mvc.perform(put("/api/v1" + path)
                .header("Authorization", bearer(token))
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(payload)));
    }
}
