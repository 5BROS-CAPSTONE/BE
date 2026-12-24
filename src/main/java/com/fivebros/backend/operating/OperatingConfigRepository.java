package com.fivebros.backend.operating;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

interface OperatingConfigRepository extends JpaRepository<OperatingConfigVersion, UUID> {

    Optional<OperatingConfigVersion> findFirstByActivatedAtIsNotNullAndRetiredAtIsNullOrderByVersionNoDesc();

    Optional<OperatingConfigVersion> findFirstByOrderByVersionNoDesc();

    List<OperatingConfigVersion> findTop50ByOrderByVersionNoDesc();
}
