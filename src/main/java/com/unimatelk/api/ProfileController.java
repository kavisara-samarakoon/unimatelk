package com.unimatelk.api;

import com.unimatelk.domain.AppUser;
import com.unimatelk.domain.Profile;
import com.unimatelk.service.ProfilePhotoService;
import com.unimatelk.service.ProfileService;
import com.unimatelk.service.CurrentUserService;
import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;

@RestController
public class ProfileController {
    private final CurrentUserService current;
    private final ProfileService profileService;
    private final ProfilePhotoService photos;

    public ProfileController(CurrentUserService current, ProfileService profileService, ProfilePhotoService photos) {
        this.current = current;
        this.profileService = profileService;
        this.photos = photos;
    }

    @GetMapping("/api/profile/me")
    @Transactional
    public Profile me(Authentication auth) {
        return profileService.getOrCreate(current.requireWriter(auth));
    }

    @PutMapping("/api/profile/me")
    @Transactional
    public Profile updateMe(Authentication auth, @Valid @RequestBody ProfileDtos.UpsertProfileRequest incoming) {
        AppUser user = current.requireWriter(auth);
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
    public Map<String, Object> uploadProfile(Authentication auth,
                                             @RequestParam("file") MultipartFile file) {
        return Map.of("url", photos.uploadPortrait(current.requireUser(auth), file, false));
    }

    @DeleteMapping("/api/profile/me/profile-photo")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void removeProfilePhoto(Authentication auth,
                                   @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String expected) {
        photos.removePortrait(current.requireUser(auth), expected);
    }

    @PostMapping("/api/profile/me/cover-photo")
    public Map<String, Object> uploadCover(Authentication auth,
                                           @RequestParam("file") MultipartFile file) {
        return Map.of("url", photos.uploadCover(current.requireUser(auth), file));
    }

    @DeleteMapping("/api/profile/me/cover-photo")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void removeCoverPhoto(Authentication auth,
                                 @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String expected) {
        photos.removeCover(current.requireUser(auth), expected);
    }
}
