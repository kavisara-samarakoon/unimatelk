package com.unimatelk.service;

import com.unimatelk.audit.AuditEvent.Action;
import com.unimatelk.audit.PrivilegedAudit;
import com.unimatelk.domain.AppUser;
import com.unimatelk.domain.Profile;
import com.unimatelk.repo.AppUserRepository;
import com.unimatelk.repo.ChatMemberRepository;
import com.unimatelk.repo.MessageRepository;
import com.unimatelk.repo.ProfileRepository;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.regex.Pattern;

@Service
public class UploadedMediaService {
    private static final String EXTENSION = "\\.(?i:jpg|jpeg|png|webp)";
    private static final String ID = "[1-9][0-9]{0,18}";
    private static final String UUID = "[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}";
    private static final String IMAGE_KEY = "(?:[1-9][0-9]{0,18}|" + UUID + ")";
    private static final Pattern CHAT_NAME = Pattern.compile("u" + ID + "-" + IMAGE_KEY + EXTENSION);

    private final CurrentUserService current;
    private final ChatMemberRepository members;
    private final MessageRepository messages;
    private final ProfileRepository profiles;
    private final AppUserRepository users;
    private final PrivateImageStorage storage;
    private final ProfileVisibility visibility;
    private final AdminAuthorization admins;
    private final PrivilegedAudit audit;

    public UploadedMediaService(CurrentUserService current, ChatMemberRepository members,
            MessageRepository messages, ProfileRepository profiles, AppUserRepository users,
            PrivateImageStorage storage, ProfileVisibility visibility, AdminAuthorization admins, PrivilegedAudit audit) {
        this.current = current;
        this.members = members;
        this.messages = messages;
        this.profiles = profiles;
        this.users = users;
        this.storage = storage;
        this.visibility = visibility;
        this.admins = admins;
        this.audit = audit;
    }

    public PrivateImageStorage.Image chat(Authentication principal, String roomId, String filename) {
        AppUser viewer = current.requireUser(principal);
        long room = positiveId(roomId);
        requireName(CHAT_NAME, filename);
        if (members.countAccessiblePeers(room, viewer.getId()) != 1) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        String relative = "chat/" + roomId + "/" + filename;
        String url = "/uploads/" + relative;
        // Compare again in Java: the database may use a case-insensitive collation.
        boolean referenced = messages.findByRoomIdAndTypeAndAttachmentUrl(room, "IMAGE", url).stream()
                .anyMatch(message -> "IMAGE".equals(message.getType()) && url.equals(message.getAttachmentUrl())
                        && messages.countHidden(message.getId(), viewer.getId()) == 0);
        if (!referenced) throw notFound();
        return storage.read(relative);
    }

    @Transactional(readOnly = true)
    public PrivateImageStorage.Image chatHistory(Authentication principal, String roomId, String messageId) {
        AppUser viewer = current.requireUser(principal);
        long room = positiveId(roomId);
        if (members.countArchivedPeers(room, viewer.getId()) != 1) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        var message = messages.findById(positiveId(messageId)).orElseThrow(UploadedMediaService::notFound);
        String prefix = "/uploads/chat/" + roomId + "/";
        String url = message.getAttachmentUrl();
        if (!message.getRoom().getId().equals(room) || !"IMAGE".equals(message.getType())
                || url == null || !url.startsWith(prefix) || messages.countHidden(message.getId(), viewer.getId()) != 0) throw notFound();
        requireName(CHAT_NAME, url.substring(prefix.length()));
        return storage.read(url.substring("/uploads/".length()));
    }

    public PrivateImageStorage.Image profile(Authentication principal, String userId, String filename) {
        return readProfile(principal, "profiles/" + userId + "/" + filename);
    }

    public PrivateImageStorage.Image legacyProfile(Authentication principal, String filename) {
        if (filename.contains("/")) throw notFound();
        return readProfile(principal, filename);
    }

    private PrivateImageStorage.Image readProfile(Authentication principal, String relative) {
        AppUser viewer = current.requireUser(principal);
        var path = ProfileMediaPath.parse(relative);
        if (path == null) throw notFound();

        AppUser owner = users.findById(path.ownerId()).orElseThrow(UploadedMediaService::notFound);
        boolean peerCanView = viewer.getId().equals(owner.getId()) || visibility.canViewPeer(viewer, owner);
        if (!peerCanView) {
            if (!admins.isApprovedAdmin(principal, viewer)) throw notFound();
            audit.profileMediaException(viewer.getId(), owner.getId());
        }

        String url = "/uploads/" + relative;
        Profile profile = profiles.findByUserId(owner.getId()).orElse(null);
        boolean referenced = url.equals(owner.getPictureUrl()) || (profile != null
                && (url.equals(profile.getProfilePhotoPath()) || url.equals(profile.getCoverPhotoPath())));
        if (!referenced) throw notFound();
        var image = storage.read(relative);
        if (!peerCanView) audit.disclosure(viewer.getId(), Action.PROFILE_MEDIA_EXCEPTION_READ, owner.getId());
        return image;
    }

    static boolean isChatFilename(String filename) {
        return CHAT_NAME.matcher(filename).matches();
    }

    private static long positiveId(String value) {
        if (!value.matches(ID)) throw notFound();
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException exception) {
            throw notFound();
        }
    }

    private static void requireName(Pattern pattern, String filename) {
        if (!pattern.matcher(filename).matches()) throw notFound();
    }

    private static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND);
    }
}
