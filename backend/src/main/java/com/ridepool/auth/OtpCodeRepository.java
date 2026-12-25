package com.ridepool.auth;

import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

public interface OtpCodeRepository extends JpaRepository<OtpCode, String> {

    /** Row lock so two parallel verify calls cannot both spend the same attempt budget. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from OtpCode o where o.email = :email")
    Optional<OtpCode> findForUpdate(String email);
}
