package com.fivebros.backend.fleet;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

interface UavProfileVersionRepository extends JpaRepository<UavProfileVersion, UUID> {
    Page<UavProfileVersion> findAllByUavProfileId(UUID profileId, Pageable pageable);

    Optional<UavProfileVersion> findByUavProfileIdAndVersionNo(UUID profileId, int versionNo);
}
