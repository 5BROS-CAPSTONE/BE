package com.fivebros.backend.fleet;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.*;

@Entity
@Table(name = "drone_maintenance_periods")
public class DroneMaintenancePeriod {
    enum Status {
        OPEN,
        COMPLETED,
        INCOMPLETE
    }

    @Id
    UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "drone_id", nullable = false)
    Drone drone;

    @Column(nullable = false)
    UUID openedBy;

    @Column(nullable = false)
    Instant startedAt;

    UUID closedBy;

    Instant endedAt;

    @Enumerated(EnumType.STRING)
    @Column(name = "maintenance_status", nullable = false, length = 32)
    Status status;

    @Column(nullable = false, columnDefinition = "text")
    String workDescription;

    @Column(columnDefinition = "text")
    String maintenanceNotes;

    @Column(columnDefinition = "text")
    String closeReason;

    @Column(nullable = false)
    Instant recordedAt;

    Instant closedAt;

    Integer requiredBatteryCountAtClose;

    Integer installedBatteryCountAtClose;

    protected DroneMaintenancePeriod() {}
}
