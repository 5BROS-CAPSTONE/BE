package com.fivebros.backend.fleet;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public record UavProfileResponse(
        UUID id,
        String manufacturer,
        String modelName,
        ProfileSpecifications specifications,
        List<String> capabilities,
        String sourceUrl,
        LocalDate sourceAccessedOn,
        String sourceRecordedBy,
        ProfileDataStatus dataStatus,
        String notes,
        UUID createdBy,
        UUID updatedBy,
        Instant createdAt,
        Instant updatedAt,
        long version,
        int versionNo,
        boolean active,
        Long activeDroneCount) {
    static UavProfileResponse from(UavProfile profile) {
        return from(profile, null);
    }

    static UavProfileResponse from(UavProfile profile, Long activeDroneCount) {
        // Drone.profile may be a lazy proxy; read fields from the initialized implementation.
        profile = org.hibernate.Hibernate.unproxy(profile, UavProfile.class);
        UavProfileVersion version = org.hibernate.Hibernate.unproxy(profile.currentVersion, UavProfileVersion.class);
        return new UavProfileResponse(
                profile.id,
                profile.manufacturer,
                profile.modelName,
                version.specifications(),
                version.capabilities.stream().sorted().toList(),
                version.sourceUrl,
                version.sourceAccessedOn,
                version.sourceRecordedBy,
                version.dataStatus,
                profile.notes,
                profile.createdBy,
                profile.updatedBy,
                profile.createdAt,
                profile.updatedAt,
                profile.version,
                version.versionNo,
                profile.deactivatedAt == null,
                activeDroneCount);
    }
}
