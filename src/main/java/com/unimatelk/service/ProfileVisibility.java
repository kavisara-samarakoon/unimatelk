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

    public boolean canViewPeer(AppUser viewer, AppUser owner) {
        return "ACTIVE".equals(owner.getStatus()) && !blocks.existsEitherDirection(viewer, owner);
    }
}
