package com.unimatelk.api;

import com.unimatelk.audit.AuditEvent.Action;
import com.unimatelk.audit.PrivilegedAudit;
import com.unimatelk.domain.AppUser;
import com.unimatelk.domain.Profile;
import com.unimatelk.repo.ProfileRepository;
import com.unimatelk.service.AdminAuthorization;
import com.unimatelk.service.CurrentUserService;
import com.unimatelk.service.MatchRequestService;
import com.unimatelk.service.ProfileVisibility;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/profiles")
public class PublicProfileController {

    private final CurrentUserService current;
    private final ProfileRepository profileRepo;
    private final MatchRequestService matchRequestService;
    private final AdminAuthorization authorization;
    private final ProfileVisibility visibility;
    private final PrivilegedAudit audit;

    public PublicProfileController(CurrentUserService current, ProfileRepository profileRepo,
                                   MatchRequestService matchRequestService, AdminAuthorization authorization,
                                   ProfileVisibility visibility, PrivilegedAudit audit) {
        this.current = current;
        this.profileRepo = profileRepo;
        this.matchRequestService = matchRequestService;
        this.authorization = authorization;
        this.visibility = visibility;
        this.audit = audit;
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
            @PathVariable Long userId,
            @RequestParam(required = false) String view
    ) {
        AppUser me = current.requireUser(auth);
        boolean peerView = "peer".equals(view);
        Profile p = profileRepo.findByUserId(userId).orElseThrow(() -> peerView
                ? new ResponseStatusException(HttpStatus.NOT_FOUND, "Profile not found")
                : new IllegalArgumentException("Profile not found"));

        boolean isMe = me.getId().equals(userId);
        boolean isAdmin = !peerView && authorization.isApprovedAdmin(auth, me);
        boolean peerCanView = isMe || (peerView ? visibility.canDiscoverPeer(me, p.getUser()) : visibility.canViewPeer(me, p.getUser()));
        if (peerView && !peerCanView) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Profile not found");
        if (!peerCanView && !isAdmin) {
            throw new IllegalArgumentException("Profile not found");
        }

        boolean matched = !isMe && matchRequestService.isMatched(me, p.getUser());

        boolean sharedWithMatch = matched && p.isContactVisible();
        boolean showContact = isMe || isAdmin || sharedWithMatch;
        // The legacy moderation bypass does not grant access to newly introduced contact values.
        boolean showNewContacts = sharedWithMatch && peerCanView;
        String phone = showContact ? p.getPhone() : null;
        String facebook = showContact ? ProfileContactValues.facebookUrl(p.getFacebookUrl()) : null;
        String instagram = showContact ? ProfileContactValues.instagramUrl(p.getInstagramUrl()) : null;
        if (isAdmin && !isMe && (!peerCanView || (!sharedWithMatch
                && (phone != null || facebook != null || instagram != null)))) {
            audit.disclosure(me.getId(), Action.PROFILE_EXCEPTION_READ, userId);
        }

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
                phone,
                facebook,
                instagram,
                isMe || (showNewContacts && p.isShareWhatsapp()) ? p.getWhatsappNumber() : null,
                isMe || (showNewContacts && p.isShareContactEmail()) ? p.getContactEmail() : null,
                isMe || (showNewContacts && p.isShareX()) ? p.getXUrl() : null
        );
    }
}
