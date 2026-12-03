package com.unimatelk.repo;

import com.unimatelk.domain.AppUser;
import com.unimatelk.domain.Profile;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface ProfileRepository extends JpaRepository<Profile, Long> {
    Optional<Profile> findByUser(AppUser user);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Profile p where p.user = :user")
    Optional<Profile> lockByUser(@Param("user") AppUser user);

    // Read the current column value even when the transaction already has a repeatable-read snapshot.
    @Query(value = "SELECT gender FROM profiles WHERE user_id = :userId FOR UPDATE", nativeQuery = true)
    Optional<String> lockDeclaredGender(@Param("userId") Long userId);

    Optional<Profile> findByUserId(Long userId);
}
