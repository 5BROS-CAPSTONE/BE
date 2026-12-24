package com.fivebros.backend.area;

import java.util.Optional;
import java.util.UUID;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

public interface FieldRepository extends JpaRepository<Field, UUID>, JpaSpecificationExecutor<Field> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select f from Field f where f.id = :id")
    Optional<Field> findForUpdate(UUID id);
}
