package com.fivebros.backend.fleet;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

import jakarta.persistence.*;

@Entity
@Table(name = "batteries")
public class Battery extends FleetRecord {
    @Column(nullable = false, unique = true, columnDefinition = "text")
    String serialNumber;

    @Column(nullable = false)
    BigDecimal nominalCapacityAh;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "uav_profile_id", nullable = false)
    UavProfile uavProfile;

    LocalDate firstUsedOn;

    @Column(columnDefinition = "text")
    String externalSourceKey;

    Instant deactivatedAt;

    UUID deactivatedBy;

    protected Battery() {}

    Battery(UUID actor, Instant now, String serial, BigDecimal capacity, UavProfile profile, LocalDate firstUsedOn) {
        super(actor, now);
        serialNumber = serial;
        nominalCapacityAh = capacity;
        uavProfile = profile;
        this.firstUsedOn = firstUsedOn;
    }
}
