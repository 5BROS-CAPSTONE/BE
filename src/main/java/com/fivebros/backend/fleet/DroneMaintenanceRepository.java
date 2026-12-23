package com.fivebros.backend.fleet;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

interface DroneMaintenanceRepository extends JpaRepository<DroneMaintenancePeriod, UUID> {
    boolean existsByDroneIdAndStatus(UUID droneId, DroneMaintenancePeriod.Status status);

    Optional<DroneMaintenancePeriod> findByIdAndDroneId(UUID id, UUID droneId);

    Page<DroneMaintenancePeriod> findAllByDroneId(UUID droneId, Pageable pageable);
}
