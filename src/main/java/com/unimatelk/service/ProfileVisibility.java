package com.unimatelk.service;

import com.unimatelk.domain.AppUser;
import com.unimatelk.repo.BlockRepository;
import org.springframework.stereotype.Service;

@Service
public class ProfileVisibility {
    private final BlockRepository blocks;

    public ProfileVisibility(BlockRepository blocks) {
        this.blocks = blocks;
    }

    static boolean enforcing(AppUser viewer) {
        return viewer.authenticationEvidence() != null && viewer.authenticationEvidence().enforcing();
    }

    static boolean eligibleForDiscovery(AppUser viewer, AppUser owner) {
        return "ACTIVE".equals(owner.getStatus()) && !owner.isIdentityHeld()
                && (!enforcing(viewer) || owner.isEmailVerified());
    }

    public boolean canDiscoverPeer(AppUser viewer, AppUser owner) {
        return eligibleForDiscovery(viewer, owner) && !blocks.existsEitherDirection(viewer, owner);
    }

    public boolean canViewPeer(AppUser viewer, AppUser owner) {
        return "ACTIVE".equals(owner.getStatus()) && !blocks.existsEitherDirection(viewer, owner);
    }
}
