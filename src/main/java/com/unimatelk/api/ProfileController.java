package com.unimatelk.api;

import com.unimatelk.domain.AppUser;
import com.unimatelk.domain.Profile;
import com.unimatelk.service.ProfileService;
import com.unimatelk.service.StorageService;
import com.unimatelk.service.CurrentUserService;
import jakarta.validation.Valid;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;

@RestController
public class ProfileController {
    private final CurrentUserService current;
    private final ProfileService profileService;
    private final StorageService storageService;

    public ProfileController(CurrentUserService current, ProfileService profileService, StorageService storageService) {
        this.current = current;
        this.profileService = profileService;
        this.storageService = storageService;
    }

    @GetMapping("/api/profile/me")
    public Profile me(Authentication auth) {
        return profileService.getOrCreate(current.requireUser(auth));
    }

    @PutMapping("/api/profile/me")
    public Profile updateMe(Authentication auth, @Valid @RequestBody ProfileDtos.UpsertProfileRequest incoming) {
        AppUser user = current.requireUser(auth);
        ProfileContactValues.validateSocialLinks(incoming);
        Profile p = profileService.getOrCreate(user);

        p.setCampus(incoming.campus() == null ? "" : incoming.campus().trim());
        p.setDegree(incoming.degree() == null ? "" : incoming.degree().trim());
        p.setYearOfStudy(incoming.yearOfStudy() == null ? 1 : incoming.yearOfStudy());
        p.setGender(incoming.gender() == null ? "" : incoming.gender().trim());
        p.setGenderPreference(incoming.genderPreference() == null ? "" : incoming.genderPreference().trim());

        p.setMoveInMonth(incoming.moveInMonth() == null ? null : incoming.moveInMonth().trim());
        p.setBio(incoming.bio() == null ? null : incoming.bio().trim());
        p.setPhone(incoming.phone() == null ? null : incoming.phone().trim());
        p.setFacebookUrl(incoming.facebookUrl() == null ? null : incoming.facebookUrl().trim());
        p.setInstagramUrl(incoming.instagramUrl() == null ? null : incoming.instagramUrl().trim());
        if (incoming.contactVisible() != null) {
            p.setContactVisible(incoming.contactVisible());
        }

        return profileService.save(p);
    }

    @PostMapping("/api/profile/me/profile-photo")
    @Transactional
    public Map<String, Object> uploadProfile(Authentication auth,
                                             @RequestParam("file") MultipartFile file) {
        AppUser u = current.requireUser(auth);
        String url = storageService.storeProfileImage(u.getId(), file, "profile");
        Profile p = profileService.getOrCreate(u);
        p.setProfilePhotoPath(url);
        profileService.save(p);

        return Map.of("url", url);
    }

    @PostMapping("/api/profile/me/cover-photo")
    @Transactional
    public Map<String, Object> uploadCover(Authentication auth,
                                           @RequestParam("file") MultipartFile file) {
        AppUser u = current.requireUser(auth);
        String url = storageService.storeProfileImage(u.getId(), file, "cover");
        Profile p = profileService.getOrCreate(u);
        p.setCoverPhotoPath(url);
        profileService.save(p);

        return Map.of("url", url);
    }
}
