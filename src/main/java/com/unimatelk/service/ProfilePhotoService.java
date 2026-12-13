package com.unimatelk.service;

import com.unimatelk.domain.AppUser;
import com.unimatelk.domain.Profile;
import com.unimatelk.repo.AppUserRepository;
import com.unimatelk.repo.ProfileRepository;
import com.unimatelk.security.AccountEvidence;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.util.Objects;

@Service
public class ProfilePhotoService {
    private final AppUserRepository users;
    private final ProfileRepository profiles;
    private final StorageService storage;

    public ProfilePhotoService(AppUserRepository users, ProfileRepository profiles, StorageService storage) {
        this.users = users;
        this.profiles = profiles;
        this.storage = storage;
    }

    @Transactional
    public String uploadPortrait(AppUser requester, MultipartFile file, boolean legacy) {
        String url = legacy ? storage.storeLegacyProfileImage(requester.getId(), file)
                : storage.storeProfileImage(requester.getId(), file, "profile");
        AppUser owner = lockOwner(requester);
        Profile profile = lockOrCreateProfile(owner);
        if (sharesOwnedPortrait(owner, profile) || (legacy && owner.getPictureUrl() == null)) {
            owner.setPictureUrl(url);
        }
        profile.setProfilePhotoPath(url);
        profiles.save(profile);
        return url;
    }

    @Transactional
    public String uploadCover(AppUser requester, MultipartFile file) {
        String url = storage.storeProfileImage(requester.getId(), file, "cover");
        Profile profile = lockOrCreateProfile(lockOwner(requester));
        profile.setCoverPhotoPath(url);
        profiles.save(profile);
        return url;
    }

    @Transactional
    public void removePortrait(AppUser requester, String expected) {
        AppUser owner = lockOwner(requester);
        Profile profile = profiles.lockByUser(owner).orElse(null);
        requireMatchingPhoto(expected, profile == null ? null : profile.getProfilePhotoPath());
        if (profile != null) {
            if (sharesOwnedPortrait(owner, profile)) owner.setPictureUrl(null);
            profile.setProfilePhotoPath(null);
        }
    }

    @Transactional
    public void removeCover(AppUser requester, String expected) {
        Profile profile = profiles.lockByUser(lockOwner(requester)).orElse(null);
        requireMatchingPhoto(expected, profile == null ? null : profile.getCoverPhotoPath());
        if (profile != null) profile.setCoverPhotoPath(null);
    }

    // The precondition is compared under the same locks as uploads. Removal only
    // clears references, so rollback and references in other fields remain safe.
    private static void requireMatchingPhoto(String expected, String current) {
        if (expected != null && (current == null || !expected.equals("\"" + current + "\""))) {
            throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED, "This photo has changed. Reload your profile and try again.");
        }
    }

    private static boolean sharesOwnedPortrait(AppUser owner, Profile profile) {
        String portrait = profile.getProfilePhotoPath();
        return Objects.equals(portrait, owner.getPictureUrl()) && ProfileMediaPath.isOwnedPortrait(portrait, owner.getId());
    }

    // Take the user lock first and load both rows in this transaction, after resolving the session.
    private AppUser lockOwner(AppUser requester) {
        var evidence = requester.authenticationEvidence();
        if (evidence != null && evidence.enforcing()) {
            evidence.checkLocked(users.lockAccountState(evidence.accountId()).orElseThrow(AccountEvidence::unauthorized));
        }
        AppUser owner = users.lockById(requester.getId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED));
        if (owner.getCredentialVersion() != (evidence == null ? requester.getCredentialVersion() : evidence.version())
                || !Objects.equals(owner.getEmail(), requester.getEmail())
                || !Objects.equals(owner.getAuthProvider(), requester.getAuthProvider())) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
        if (!"ACTIVE".equals(owner.getStatus())) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        return owner;
    }

    private Profile lockOrCreateProfile(AppUser owner) {
        return profiles.lockByUser(owner).orElseGet(() -> {
            Profile profile = new Profile();
            profile.setUser(owner);
            return profile;
        });
    }
}
