package com.unimatelk.service;

import com.unimatelk.domain.AppUser;
import com.unimatelk.domain.Profile;
import com.unimatelk.repo.AppUserRepository;
import com.unimatelk.repo.ProfileRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ProfileService {

    private final ProfileRepository repo;
    private final AppUserRepository users;

    public ProfileService(ProfileRepository repo) {
        this(repo, null);
    }

    @Autowired
    public ProfileService(ProfileRepository repo, AppUserRepository users) {
        this.repo = repo;
        this.users = users;
    }

    @Transactional
    public Profile getOrCreate(AppUser user) {
        if (user == null || user.getId() == null) {
            throw new IllegalArgumentException("Valid user is required");
        }
        return repo.findByUser(user).orElseGet(() -> {
            // Serialize per-user creation on the existing user PK and re-read via FOR UPDATE
            // so MySQL REPEATABLE READ bypasses stale outer snapshots without extra connections.
            if (users != null) {
                users.lockById(user.getId());
            }
            return repo.lockByUser(user).orElseGet(() -> {
                Profile p = new Profile();
                p.setUser(user);
                return repo.save(p);
            });
        });
    }

    public Profile save(Profile p) { return repo.save(p); }
}
