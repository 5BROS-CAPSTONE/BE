package com.fivebros.backend.fleet;

import java.util.Optional;
import java.util.UUID;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface UavProfileRepository extends JpaRepository<UavProfile, UUID>, JpaSpecificationExecutor<UavProfile> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from UavProfile p where p.id = :id")
    Optional<UavProfile> findForUpdate(UUID id);

    // The initial pointer is part of creation, so the externally visible optimistic version starts at zero.
    @Modifying
    @Query(value = "update public.uav_profiles set current_version_id = :versionId where id = :id", nativeQuery = true)
    void selectInitialVersion(UUID id, UUID versionId);

    long countByDeactivatedAtIsNull();

    boolean existsByIdentityKeyAndIdNot(String identityKey, UUID id);
}
