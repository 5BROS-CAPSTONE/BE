package com.fivebros.backend.fleet;

import java.time.Instant;
import java.util.*;

import jakarta.persistence.*;

@Entity
@Table(name = "uav_profiles")
public class UavProfile extends FleetRecord {
    @Column(nullable = false, length = 100)
    String manufacturer;

    @Column(nullable = false, length = 160)
    String modelName;

    @Column(nullable = false, unique = true, length = 261)
    String identityKey;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "current_version_id")
    UavProfileVersion currentVersion;

    Instant deactivatedAt;

    UUID deactivatedBy;

    @Column(columnDefinition = "text")
    String deactivationReason;

    @Column(length = 8000)
    String notes;

    protected UavProfile() {}

    UavProfile(UUID actor, Instant now, UavProfileRequest request) {
        super(actor, now);
        update(request, actor, now);
    }

    void update(UavProfileRequest request, UUID actor, Instant now) {
        manufacturer = request.manufacturer().strip();
        modelName = request.modelName().strip();
        identityKey = identityKey(manufacturer, modelName);
        notes = clean(request.notes());
        touch(actor, now);
    }

    static String identityKey(String manufacturer, String modelName) {
        return manufacturer.strip().toLowerCase(Locale.ROOT) + "\n"
                + modelName.strip().toLowerCase(Locale.ROOT);
    }

    static String clean(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }
}
