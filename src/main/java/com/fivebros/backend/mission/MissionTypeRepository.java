package com.fivebros.backend.mission;

import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

interface MissionTypeRepository extends JpaRepository<MissionType, UUID> {

    boolean existsByCode(String code);

    List<MissionType> findAllByOrderByNameAscCodeAsc();

    List<MissionType> findByActiveTrueOrderByNameAscCodeAsc();
}
