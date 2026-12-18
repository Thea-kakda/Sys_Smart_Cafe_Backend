package com.smartcoffee.modules.auth.persistence;
import com.smartcoffee.modules.auth.domain.AuthSession;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AuthSessionRepository extends JpaRepository<AuthSession, UUID> {
    Optional<AuthSession> findByRefreshTokenHash(String hash);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from AuthSession s where s.refreshTokenHash = :hash")
    Optional<AuthSession> findByRefreshTokenHashForUpdate(@Param("hash") String hash);

    @Modifying
    @Query("update AuthSession s set s.revokedAt=CURRENT_TIMESTAMP "
            + "where s.userId=:userId and s.revokedAt is null")
    int revokeAll(@Param("userId") UUID userId);

    @Modifying
    @Query("update AuthSession s set s.revokedAt=CURRENT_TIMESTAMP "
            + "where s.tokenFamilyId=:family and s.revokedAt is null")
    int revokeFamily(@Param("family") UUID familyId);
}

