package com.fivebros.backend.fleet;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

interface BatteryRepository extends JpaRepository<Battery, UUID> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select b from Battery b where b.id = :id")
    Optional<Battery> findForUpdate(UUID id);

    boolean existsBySerialNumber(String serial);

    boolean existsBySerialNumberAndIdNot(String serial, UUID id);

    @Query("select b.id as id, b.serialNumber as serial from Battery b where b.serialNumber in :serials")
    List<SerialMatch> findSerials(Collection<String> serials);

    interface SerialMatch {
        UUID getId();

        String getSerial();
    }
}
