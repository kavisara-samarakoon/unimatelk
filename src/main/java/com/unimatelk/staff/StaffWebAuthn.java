package com.unimatelk.staff;

import com.webauthn4j.WebAuthnManager;
import com.webauthn4j.converter.util.ObjectConverter;
import com.webauthn4j.credential.CredentialRecordImpl;
import com.webauthn4j.data.*;
import com.webauthn4j.data.attestation.authenticator.AAGUID;
import com.webauthn4j.data.attestation.authenticator.AttestedCredentialData;
import com.webauthn4j.data.attestation.authenticator.COSEKey;
import com.webauthn4j.data.attestation.statement.COSEAlgorithmIdentifier;
import com.webauthn4j.data.client.Origin;
import com.webauthn4j.data.client.challenge.DefaultChallenge;
import com.webauthn4j.server.ServerProperty;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Set;

@Component
@ConditionalOnProperty(name = "app.identity.mode", havingValue = "enforcing")
class StaffWebAuthn {
    static final int ALGORITHM = -7;
    private final String rpId;
    private final Origin origin;
    private final WebAuthnManager verifier = WebAuthnManager.createNonStrictWebAuthnManager();
    private final ObjectConverter converter = new ObjectConverter();

    StaffWebAuthn(@Value("${app.staff.webauthn.rp-id:}") String rpId,
                  @Value("${app.staff.webauthn.origin:}") String origin,
                  @Value("${app.staff.webauthn.disposable-loopback:false}") boolean loopback) {
        this.rpId = rpId;
        this.origin = rpId.isEmpty() && origin.isEmpty() ? null : trustedOrigin(rpId, origin, loopback);
    }

    boolean configured() { return origin != null; }
    String rpId() { return rpId; }

    private static Origin trustedOrigin(String rpId, String text, boolean loopback) {
        URI uri;
        try { uri = URI.create(text); }
        catch (IllegalArgumentException invalid) { throw new IllegalStateException("Invalid staff WebAuthn origin"); }
        String host = uri.getHost();
        boolean validHost = host != null && (host.equals(rpId) || host.endsWith("." + rpId));
        boolean secure = "https".equals(uri.getScheme());
        boolean local = loopback && "http".equals(uri.getScheme()) && "localhost".equals(host) && host.equals(rpId);
        boolean exact = host != null && text.equals(uri.getScheme() + "://" + host
                + (uri.getPort() < 0 ? "" : ":" + uri.getPort()));
        if (!validHost || !exact || !secure && !local || !rpId.contains(".") && !"localhost".equals(rpId)) {
            throw new IllegalStateException("Invalid staff WebAuthn origin or RP ID");
        }
        return Origin.create(text);
    }

    StaffCredentialStore.Credential register(byte[] challenge, byte[] id, byte[] attestation, byte[] clientData) {
        var params = new RegistrationParameters(server(challenge), List.of(
                new PublicKeyCredentialParameters(PublicKeyCredentialType.PUBLIC_KEY, COSEAlgorithmIdentifier.ES256)),
                true, true);
        var result = verifier.verify(new RegistrationRequest(attestation, clientData, Set.of()), params);
        var data = result.getAttestationObject().getAuthenticatorData();
        var credential = data.getAttestedCredentialData();
        if (credential == null || !Arrays.equals(id, credential.getCredentialId())) throw StaffSession.denied();
        var key = converter.getCborConverter().writeValueAsBytes(credential.getCOSEKey());
        return new StaffCredentialStore.Credential(id, key, credential.getAaguid().getBytes(), data.getSignCount(),
                data.isFlagBE(), data.isFlagBS(), false);
    }

    Assertion authenticate(byte[] challenge, long accountId, StaffCredentialStore.Credential key,
                           byte[] userHandle, byte[] data, byte[] clientData, byte[] signature) {
        if (userHandle != null && !Arrays.equals(userHandle(accountId), userHandle)) throw StaffSession.denied();
        var publicKey = converter.getCborConverter().readValue(key.publicKey(), COSEKey.class);
        var attested = new AttestedCredentialData(new AAGUID(key.aaguid()), key.id(), publicKey);
        var record = new CredentialRecordImpl(null, true, key.backupEligible(), key.backedUp(), key.counter(),
                attested, null, null, null, null);
        var params = new AuthenticationParameters(server(challenge), record, List.of(key.id()), true, true);
        var result = verifier.verify(new AuthenticationRequest(key.id(), userHandle, data, clientData, signature), params);
        var auth = result.getAuthenticatorData();
        return new Assertion(auth.getSignCount(), auth.isFlagBS());
    }

    record Assertion(long counter, boolean backedUp) {}

    private ServerProperty server(byte[] challenge) {
        if (origin == null) throw StaffSession.denied();
        return new ServerProperty(origin, rpId, new DefaultChallenge(challenge));
    }

    static byte[] userHandle(long id) { return ByteBuffer.allocate(8).putLong(id).array(); }
    static String encode(byte[] bytes) { return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes); }

    static byte[] decode(String text, int max) {
        if (text == null || text.isEmpty() || text.length() > (max * 4 + 2) / 3) throw StaffSession.denied();
        try {
            byte[] bytes = Base64.getUrlDecoder().decode(text);
            if (bytes.length > max || !encode(bytes).equals(text)) throw StaffSession.denied();
            return bytes;
        } catch (IllegalArgumentException invalid) {
            throw StaffSession.denied();
        }
    }
}
