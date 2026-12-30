package com.unimatelk.config;

import com.unimatelk.audit.PrivilegedAudit;
import com.unimatelk.audit.PrivilegedAuditFilter;
import com.unimatelk.identity.IdentityRegistrationLock;
import com.unimatelk.identity.IdentityRollout;
import com.unimatelk.security.GoogleAccountPrincipal;
import com.unimatelk.security.StudentSessions;
import com.unimatelk.service.AdminAuthorization;
import com.unimatelk.service.CurrentUserService;
import jakarta.servlet.http.HttpServletRequest;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.env.Environment;
import org.springframework.context.annotation.Bean;
import org.springframework.security.oauth2.client.endpoint.OAuth2AccessTokenResponseClient;
import org.springframework.security.oauth2.client.endpoint.OAuth2AuthorizationCodeGrantRequest;
import org.springframework.security.oauth2.client.endpoint.RestClientAuthorizationCodeTokenResponseClient;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestRedirectFilter;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.authorization.AuthenticatedAuthorizationManager;
import org.springframework.security.authentication.InsufficientAuthenticationException;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.header.writers.DelegatingRequestMatcherHeaderWriter;
import org.springframework.security.web.header.writers.StaticHeadersWriter;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfFilter;
import org.springframework.security.web.context.SecurityContextHolderFilter;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.web.server.ResponseStatusException;

@Configuration
public class SecurityConfig {

    @Bean
    StudentSessions studentSessions() { return new StudentSessions(); }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http, ObjectProvider<ClientRegistrationRepository> registrations,
                                                    ObjectProvider<GoogleOidcUserService> googleUsers,
                                                    ObjectProvider<CurrentUserService> accounts,
                                                    ObjectProvider<ChatBrokerAdmission> chatAdmission,
                                                    ObjectProvider<IdentityRegistrationLock> registrationLock,
                                                    ObjectProvider<PrivilegedAudit> audit,
                                                    ObjectProvider<AdminAuthorization> staff,
                                                    ObjectProvider<OAuth2AccessTokenResponseClient<OAuth2AuthorizationCodeGrantRequest>> tokenExchange,
                                                    ObjectProvider<GoogleTokenRevocation> googleTokenRevocation,
                                                    StudentSessions studentSessions,
                                                    Environment environment) throws Exception {

        boolean recoveryEnabled = environment.getProperty("app.recovery.enabled", Boolean.class, false);
        boolean docsEnabled = environment.getProperty("app.docs.enabled", Boolean.class, false);
        boolean enforcing = IdentityRollout.ENFORCING.equals(environment.getProperty(IdentityRollout.MODE));
        var registrationRepository = registrations.getIfAvailable();
        boolean googleAvailable = GoogleOidcFlow.isAvailable(registrationRepository);
        AuthorizationManager<RequestAuthorizationContext> live = (authentication, request) -> {
            var principal = authentication.get();
            try {
                accounts.getObject().requireUser(principal);
                return new AuthorizationDecision(true);
            } catch (ResponseStatusException denied) {
                if (denied.getStatusCode().value() == 401) {
                    if (principal instanceof OAuth2AuthenticationToken) discardStaleSession(request.getRequest());
                    throw new InsufficientAuthenticationException("Invalid account identity");
                }
                return new AuthorizationDecision(false);
            }
        };
        AuthorizationManager<RequestAuthorizationContext> workspace = enforcing ? live : AuthenticatedAuthorizationManager.authenticated();
        http.authorizeHttpRequests(auth -> {
            if (enforcing) {
                if (googleAvailable) {
                    auth.requestMatchers(HttpMethod.GET, GoogleOidcFlow.START, GoogleOidcFlow.CALLBACK).permitAll();
                }
                auth.requestMatchers("/oauth2/authorization/**", "/login/oauth2/code/**").denyAll();
                auth.requestMatchers(HttpMethod.POST, "/api/auth/verification/resend", "/api/auth/verification/confirm",
                        "/api/auth/migration/prove", "/api/auth/migration/complete").permitAll();
                auth.requestMatchers(HttpMethod.GET, "/api/auth/session").permitAll();
            }
            auth
                // Public pages + assets
                .requestMatchers(
                        "/", "/index.html",
                        "/home.html", "/profile.html", "/preferences.html",
                        "/matches.html", "/requests.html", "/chat.html", "/admin.html", "/friends.html", "/reset.html",
                        "/css/**", "/js/**", "/images/**", "/favicon.ico",
                        "/login**", "/oauth2/**",
                        "/actuator/health"
                ).permitAll()
                .requestMatchers("/swagger-ui.html", "/swagger-ui/**", "/v3/api-docs/**")
                .access((authentication, request) -> new AuthorizationDecision(docsEnabled))
                .requestMatchers("/actuator/**").denyAll()

                // APIs require login
                .requestMatchers(HttpMethod.POST, "/api/auth/signup", "/api/auth/login").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/csrf", "/api/auth/recovery-availability", GoogleOidcFlow.AVAILABILITY).permitAll()
                .requestMatchers(HttpMethod.POST, "/api/auth/forgot", "/api/auth/reset")
                .access((authentication, request) -> new AuthorizationDecision(recoveryEnabled));

            if (enforcing) auth.requestMatchers("/ws", "/ws/**").access((authentication, request) -> {
                var admission = chatAdmission.getObject();
                if (!admission.acquire()) return new AuthorizationDecision(false);
                try {
                    return workspace.authorize(authentication, request);
                } finally {
                    admission.release();
                }
            });
            auth.requestMatchers("/api/**").access(workspace)
                .requestMatchers(HttpMethod.GET, "/uploads/chat/{roomId}/{filename}",
                        "/uploads/chat-history/{roomId}/{messageId}",
                        "/uploads/profiles/{userId}/{filename}", "/uploads/{filename}").access(workspace)
                .requestMatchers(HttpMethod.HEAD, "/uploads/chat/{roomId}/{filename}",
                        "/uploads/chat-history/{roomId}/{messageId}",
                        "/uploads/profiles/{userId}/{filename}", "/uploads/{filename}").access(workspace)
                .requestMatchers("/uploads", "/uploads/**").denyAll()
                .anyRequest().permitAll();
        });

        // APIs, protected media, and non-health actuator routes return 401 instead of a login redirect.
        RequestMatcher apiMatcher = request -> {
            String uri = request.getRequestURI();
            String path = uri == null ? "" : uri.substring(request.getContextPath().length());
            return path.startsWith("/api/") || path.equals("/uploads") || path.startsWith("/uploads/")
                    || (path.startsWith("/actuator/") && !path.equals("/actuator/health"))
                    || path.equals("/actuator") || path.equals("/ws") || path.startsWith("/ws/")
                    || (!docsEnabled && (path.equals("/swagger-ui.html") || path.startsWith("/swagger-ui/")
                        || path.startsWith("/v3/api-docs")));
        };

        http.exceptionHandling(ex -> ex
                .defaultAuthenticationEntryPointFor(
                        new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED),
                        apiMatcher
                )
        );

        // Enforce CSRF for API writes and logout; WebSocket paths remain temporarily exempt.
        http.csrf(csrf -> csrf
                .csrfTokenRepository(CookieCsrfTokenRepository.withHttpOnlyFalse())
                .ignoringRequestMatchers("/ws/**")
        );

        var paths = PathPatternRequestMatcher.withDefaults();
        var proofRoutes = new OrRequestMatcher(paths.matcher("/reset.html"), paths.matcher("/welcome/verify-email"),
                paths.matcher("/welcome/migrate-account"), paths.matcher("/welcome/confirm-email-change"),
                paths.matcher("/welcome/confirm-email-change/"), paths.matcher("/api/auth/verification/**"),
                paths.matcher("/welcome/confirm-account-deletion"), paths.matcher("/welcome/confirm-account-deletion/"),
                paths.matcher("/api/auth/account-deletion/**"),
                paths.matcher("/api/auth/migration/**"), paths.matcher("/api/auth/email-change"),
                paths.matcher("/api/auth/email-change/**"));
        var privateAuthRoutes = new OrRequestMatcher(proofRoutes, paths.matcher(GoogleOidcFlow.START),
                paths.matcher(GoogleOidcFlow.CALLBACK));
        http.headers(headers -> headers.addHeaderWriter(new DelegatingRequestMatcherHeaderWriter(privateAuthRoutes,
                new StaticHeadersWriter("Referrer-Policy", "no-referrer"))));

        // Force CSRF cookie generation (optional)
        if (enforcing) http.addFilterBefore(studentSessions.expiryFilter(), SecurityContextHolderFilter.class);
        http.addFilterAfter(new PrivilegedAuditFilter(audit, staff), SecurityContextHolderFilter.class);
        http.addFilterAfter(new CsrfCookieFilter(), CsrfFilter.class);
        if (enforcing || recoveryEnabled) http.addFilterAfter(new IdentityBodyLimit(enforcing), CsrfFilter.class);

        if (enforcing || registrationRepository != null) {
            http.addFilterBefore(new OidcSignedOutFilter(enforcing, googleAvailable, registrationLock.getIfAvailable()),
                    OAuth2AuthorizationRequestRedirectFilter.class);
        }
        if (enforcing ? googleAvailable : registrationRepository != null) {
            http.oauth2Login(oauth -> {
                oauth.userInfoEndpoint(userInfo -> userInfo.oidcUserService(googleUsers.getObject())
                        .userService(new CustomOAuth2UserService()));
                if (enforcing) {
                    var googleTokens = new GoogleSignInTokens(
                            tokenExchange.getIfAvailable(RestClientAuthorizationCodeTokenResponseClient::new),
                            googleTokenRevocation.getObject());
                    oauth.tokenEndpoint(endpoint -> endpoint.accessTokenResponseClient(googleTokens));
                    oauth.authorizedClientRepository(googleTokens);
                    oauth.redirectionEndpoint(endpoint -> endpoint.baseUri(GoogleOidcFlow.CALLBACK));
                    oauth.successHandler((request, response, authentication) -> {
                        if (authentication.getPrincipal() instanceof GoogleAccountPrincipal principal
                                && principal.hasCurrentFormat()) studentSessions.persist(request, response);
                        GoogleOidcFlow.redirect(request, response, "success");
                    });
                    oauth.failureHandler((request, response, failure) -> {
                        String outcome = failure instanceof OAuth2AuthenticationException providerFailure
                                ? switch (providerFailure.getError().getErrorCode()) {
                                    case "access_denied" -> "cancelled";
                                    case "google_mailbox_required" -> "mailbox";
                                    case "google_account_collision" -> "existing";
                                    default -> "failed";
                                } : "failed";
                        GoogleOidcFlow.redirect(request, response, outcome);
                    });
                } else {
                    oauth.defaultSuccessUrl("/home.html", true);
                }
            });
        }

        http.logout(logout -> logout
                .logoutUrl("/logout")
                .logoutSuccessUrl("/index.html")
                .invalidateHttpSession(true)
                .deleteCookies("JSESSIONID", "XSRF-TOKEN")
        );

        return http.build();
    }

    private static void discardStaleSession(HttpServletRequest request) {
        var session = request.getSession(false);
        if (session == null) return;
        try {
            // Remove the stale context so the next sign-in can proceed in this browser.
            session.invalidate();
        } catch (IllegalStateException alreadyInvalidated) {
            // Another request can discard the same session first.
        }
    }
}
