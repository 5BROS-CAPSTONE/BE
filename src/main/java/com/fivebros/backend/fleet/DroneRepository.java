package com.fivebros.backend.fleet;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import jakarta.persistence.LockModeType;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

public interface DroneRepository extends JpaRepository<Drone, UUID>, JpaSpecificationExecutor<Drone> {
    @Override
    @EntityGraph(attributePaths = "uavProfile")
    Optional<Drone> findById(UUID id);

    @Override
    @EntityGraph(attributePaths = "uavProfile")
    Page<Drone> findAll(Specification<Drone> specification, Pageable pageable);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select d from Drone d where d.id = :id")
    Optional<Drone> findForUpdate(UUID id);

    List<Drone> findAllByUavProfileIdAndStatusNotOrderByNameAscIdAsc(UUID profileId, DroneStatus status);

    boolean existsByUavProfileIdAndStatusNot(UUID profileId, DroneStatus status);

    long countByUavProfileIdAndStatusNot(UUID profileId, DroneStatus status);

    long countByStatus(DroneStatus status);

    long countByStatusNot(DroneStatus status);

    boolean existsBySerialKeyAndIdNot(String serialKey, UUID id);
}
