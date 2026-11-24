package com.unimatelk.config;

import com.unimatelk.domain.AppUser;
import com.unimatelk.repo.AppUserRepository;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.client.userinfo.DefaultOAuth2UserService;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserRequest;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.user.DefaultOAuth2User;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.*;

@Service
public class CustomOAuth2UserService extends DefaultOAuth2UserService {

    private final AppUserRepository userRepo;
    public CustomOAuth2UserService(AppUserRepository userRepo) {
        this.userRepo = userRepo;
    }

    @Override
    public OAuth2User loadUser(OAuth2UserRequest userRequest) throws OAuth2AuthenticationException {
        OAuth2User oauth = super.loadUser(userRequest);

        String email = oauth.getAttribute("email");
        String name = oauth.getAttribute("name");
        String picture = oauth.getAttribute("picture");

        if (email == null || email.isBlank()) {
            throw new OAuth2AuthenticationException("Google did not return an email.");
        }

        var existing = userRepo.findByEmail(email);
        if (existing.isPresent()) {
            if (!"GOOGLE".equals(existing.get().getAuthProvider())) {
                throw new OAuth2AuthenticationException("Unsupported account provider");
            }
        } else {
            var user = new AppUser();
            user.setEmail(email);
            user.setName(name != null ? name : "");
            user.setPictureUrl(picture);
            user.setCreatedAt(Instant.now());
            user.setLastActiveAt(user.getCreatedAt());
            user.setRole("STUDENT");
            user.setStatus("ACTIVE");
            userRepo.save(user);
        }

        Set<GrantedAuthority> authorities = new HashSet<>(oauth.getAuthorities());
        authorities.removeIf(authority -> "ROLE_ADMIN".equals(authority.getAuthority()));
        authorities.add(new SimpleGrantedAuthority("ROLE_STUDENT"));

        // provider key name to use for username
        return new DefaultOAuth2User(authorities, oauth.getAttributes(), "email");
    }
}
