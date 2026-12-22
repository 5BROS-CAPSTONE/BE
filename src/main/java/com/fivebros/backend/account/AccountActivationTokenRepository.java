package com.fivebros.backend.account;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AccountActivationTokenRepository extends JpaRepository<AccountActivationToken, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select token from AccountActivationToken token where token.tokenHash = :tokenHash")
    Optional<AccountActivationToken> findByTokenHashForUpdate(@Param("tokenHash") String tokenHash);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from AccountActivationToken token where token.userId = :userId and token.usedAt is null")
    int deleteOpenForUser(@Param("userId") UUID userId);

    /** Khách đã từng dùng link (tức là đã tự đặt mật khẩu) trong số các id được hỏi. */
    @Query("""
            select distinct token.userId from AccountActivationToken token
            where token.userId in :userIds and token.usedAt is not null
            """)
    List<UUID> findActivatedUserIds(@Param("userIds") Collection<UUID> userIds);
}
