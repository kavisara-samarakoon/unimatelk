package com.unimatelk.api;

import com.unimatelk.domain.AppUser;
import com.unimatelk.domain.Profile;
import com.unimatelk.repo.ProfileRepository;
import com.unimatelk.service.AdminAuthorization;
import com.unimatelk.service.CurrentUserService;
import com.unimatelk.service.MatchRequestService;
import com.unimatelk.service.ProfileVisibility;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/profiles")
public class PublicProfileController {

    private final CurrentUserService current;
    private final ProfileRepository profileRepo;
    private final MatchRequestService matchRequestService;
    private final AdminAuthorization authorization;
    private final ProfileVisibility visibility;

    public PublicProfileController(CurrentUserService current, ProfileRepository profileRepo,
                                   MatchRequestService matchRequestService, AdminAuthorization authorization,
                                   ProfileVisibility visibility) {
        this.current = current;
        this.profileRepo = profileRepo;
        this.matchRequestService = matchRequestService;
        this.authorization = authorization;
        this.visibility = visibility;
    }

    /**
     * View another user's profile.
     * Contact details are only visible if:
     *  - it's your own profile, OR
     *  - you are an approved administrator, OR
     *  - you have an ACCEPTED match request (chat unlocked) AND the owner enabled contactVisible
     */
    @GetMapping("/{userId}")
    public ProfileDtos.PublicProfile get(
            Authentication auth,
            @PathVariable Long userId
    ) {
        AppUser me = current.requireUser(auth);
        Profile p = profileRepo.findByUserId(userId)
                .orElseThrow(() -> new IllegalArgumentException("Profile not found"));

        boolean isMe = me.getId().equals(userId);
        boolean isAdmin = authorization.isApprovedAdmin(auth, me);
        if (!isMe && !isAdmin && !visibility.canViewPeer(me, p.getUser())) {
            throw new IllegalArgumentException("Profile not found");
        }

        boolean matched = !isMe && matchRequestService.isMatched(me, p.getUser());

        boolean sharedWithMatch = matched && p.isContactVisible();
        boolean showContact = isMe || isAdmin || sharedWithMatch;
        // The legacy moderation bypass does not grant access to newly introduced contact values.
        boolean showNewContacts = sharedWithMatch && (!isAdmin || visibility.canViewPeer(me, p.getUser()));

        return new ProfileDtos.PublicProfile(
                p.getUser().getId(),
                p.getUser().getName(),
                p.getCampus(),
                p.getDegree(),
                p.getYearOfStudy(),
                p.getGender(),
                p.getGenderPreference(),
                p.getMoveInMonth(),
                p.getBio(),
                p.getProfilePhotoPath(),
                p.getCoverPhotoPath(),
                showContact,
                showContact ? p.getPhone() : null,
                showContact ? ProfileContactValues.facebookUrl(p.getFacebookUrl()) : null,
                showContact ? ProfileContactValues.instagramUrl(p.getInstagramUrl()) : null,
                isMe || (showNewContacts && p.isShareWhatsapp()) ? p.getWhatsappNumber() : null,
                isMe || (showNewContacts && p.isShareContactEmail()) ? p.getContactEmail() : null,
                isMe || (showNewContacts && p.isShareX()) ? p.getXUrl() : null
        );
    }
}
