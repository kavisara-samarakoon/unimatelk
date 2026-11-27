package com.unimatelk.repo;

import com.unimatelk.domain.AppUser;
import com.unimatelk.domain.Preference;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface PreferenceRepository extends JpaRepository<Preference, Long> {
    Optional<Preference> findByUser(AppUser user);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Preference p where p.user = :user")
    Optional<Preference> lockByUser(@Param("user") AppUser user);
}
