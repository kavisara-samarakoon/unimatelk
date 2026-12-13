package com.unimatelk.service;

import com.unimatelk.domain.AppUser;
import com.unimatelk.domain.Preference;
import com.unimatelk.repo.AppUserRepository;
import com.unimatelk.repo.PreferenceRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PreferenceService {

    private final PreferenceRepository prefRepo;
    private final AppUserRepository users;

    public PreferenceService(PreferenceRepository prefRepo) {
        this(prefRepo, null);
    }

    @Autowired
    public PreferenceService(PreferenceRepository prefRepo, AppUserRepository users) {
        this.prefRepo = prefRepo;
        this.users = users;
    }

    @Transactional
    public Preference getOrCreate(AppUser user) {
        if (user == null || user.getId() == null) {
            throw new IllegalArgumentException("Valid user is required");
        }
        return prefRepo.findByUser(user).orElseGet(() -> {
            // Serialize per-user creation on the existing user PK and re-read via FOR UPDATE
            // so MySQL REPEATABLE READ bypasses stale outer snapshots without extra connections.
            if (users != null) {
                users.lockById(user.getId());
            }
            return prefRepo.lockByUser(user).orElseGet(() -> {
                Preference p = new Preference();
                p.setUser(user);
                return prefRepo.save(p);
            });
        });
    }

    public Preference save(Preference p) { return prefRepo.save(p); }
}
