package com.fivebros.backend.audit;

import java.time.Instant;
import java.util.Collection;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AuditEventRepository extends JpaRepository<AuditEvent, UUID>, JpaSpecificationExecutor<AuditEvent> {

    @Query("""
            select count(event) from AuditEvent event
            where event.entityType = :entityType and event.entityKey = :entityKey
              and event.actionCode = :action and event.reason = :reason and event.occurredAt > :since
            """)
    long countSince(
            @Param("entityType") String entityType,
            @Param("entityKey") String entityKey,
            @Param("action") String action,
            @Param("reason") String reason,
            @Param("since") Instant since);

    /** Lần gần nhất đối tượng có một trong các hành động này; null nếu chưa từng. */
    @Query("""
            select max(event.occurredAt) from AuditEvent event
            where event.entityType = :entityType and event.entityKey = :entityKey and event.actionCode in :actions
            """)
    Instant lastOccurrence(
            @Param("entityType") String entityType,
            @Param("entityKey") String entityKey,
            @Param("actions") Collection<String> actions);
}
