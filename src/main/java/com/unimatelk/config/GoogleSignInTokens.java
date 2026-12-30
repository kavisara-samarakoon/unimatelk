package com.unimatelk.config;

import com.unimatelk.security.GoogleAccountPrincipal;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.endpoint.OAuth2AccessTokenResponseClient;
import org.springframework.security.oauth2.client.endpoint.OAuth2AuthorizationCodeGrantRequest;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizedClientRepository;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.endpoint.OAuth2AccessTokenResponse;

/** Enforcing Google sign-in uses the ID token for identity and retains no provider API authorization. */
final class GoogleSignInTokens implements OAuth2AccessTokenResponseClient<OAuth2AuthorizationCodeGrantRequest>,
        OAuth2AuthorizedClientRepository {
    private final OAuth2AccessTokenResponseClient<OAuth2AuthorizationCodeGrantRequest> exchange;
    private final GoogleTokenRevocation revocation;

    GoogleSignInTokens(OAuth2AccessTokenResponseClient<OAuth2AuthorizationCodeGrantRequest> exchange,
                       GoogleTokenRevocation revocation) {
        this.exchange = exchange;
        this.revocation = revocation;
    }

    @Override
    public OAuth2AccessTokenResponse getTokenResponse(OAuth2AuthorizationCodeGrantRequest request) {
        if (!GoogleAccountPrincipal.REGISTRATION_ID.equals(request.getClientRegistration().getRegistrationId())) {
            throw new OAuth2AuthenticationException("google_sign_in_denied");
        }
        var response = exchange.getTokenResponse(request);
        var refresh = response.getRefreshToken();
        // Revoke the grant before Spring consumes the ID token and before any account can be provisioned.
        revocation.revoke(refresh == null ? response.getAccessToken().getTokenValue() : refresh.getTokenValue());
        return response;
    }

    @Override
    public <T extends OAuth2AuthorizedClient> T loadAuthorizedClient(String registrationId,
                                                                   Authentication principal, HttpServletRequest request) {
        return null;
    }

    @Override
    public void saveAuthorizedClient(OAuth2AuthorizedClient client, Authentication principal,
                                     HttpServletRequest request, HttpServletResponse response) {
        // Spring completes the servlet login, but the already-revoked API credentials are never cached.
    }

    @Override
    public void removeAuthorizedClient(String registrationId, Authentication principal,
                                       HttpServletRequest request, HttpServletResponse response) {
        // There is no authorized client to remove on logout or account closure.
    }
}
