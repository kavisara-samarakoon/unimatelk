package com.unimatelk.migration;

import org.flywaydb.core.api.MigrationVersion;
import tools.jackson.core.JsonToken;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.jar.JarFile;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;

record ReleaseManifest(UUID attemptId, String ownerAuthorization, String independentReview, Instant issuedAt,
                       Instant expiresAt, String environment, String targetReference, String schema, String principal,
                       String artifactSha256, String migrationsSha256, String trustSha256, String current, String target,
                       String phasePolicy, String recoveryPoint) {
    static final String MIGRATIONS_SHA256 = "7eb71ae6b0c4c02d476e6819dac4c3c10d910856a5be8171c4b1bc53226fc0a4";
    private static final String RESOURCE = "db/";
    private static final String PACKAGED = "BOOT-INF/classes/" + RESOURCE;
    private static final Pattern MIGRATION = Pattern.compile("V([0-9]+(?:_[0-9]+)*)__[a-z0-9_]+\\.sql");
    private static final JsonFactory JSON = JsonFactory.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build();
    static final int MAX_RECORD_BYTES = 8192;

    static ReleaseManifest read(byte[] bytes) {
        var fields = fields(bytes, "attemptId ownerAuthorization independentReview issuedAt expiresAt environment "
                + "targetReference schema principal artifactSha256 migrationsSha256 trustSha256 current target phasePolicy recoveryPoint");
        var approval = new ReleaseManifest(uuid(fields.get("attemptId")), reference(fields.get("ownerAuthorization")),
                reference(fields.get("independentReview")), timestamp(fields.get("issuedAt")), timestamp(fields.get("expiresAt")),
                reference(fields.get("environment")), reference(fields.get("targetReference")), fields.get("schema"),
                fields.get("principal"), digest(fields.get("artifactSha256")), digest(fields.get("migrationsSha256")),
                digest(fields.get("trustSha256")), fields.get("current"), fields.get("target"),
                reference(fields.get("phasePolicy")), reference(fields.get("recoveryPoint")));
        if (!approval.issuedAt.isBefore(approval.expiresAt) || !MIGRATIONS_SHA256.equals(approval.migrationsSha256)) {
            throw new Rejected("Invalid approval window or migration manifest digest.");
        }
        ReleaseMigrationTarget.validateSchemaAndPrincipal(approval.schema, approval.principal);
        checkpoints(approval.current, approval.target);
        return approval;
    }

    void verifyInvocation(UUID attempt, String expectedCurrent, String expectedTarget, Instant now) {
        if (!attemptId.equals(attempt) || !current.equals(expectedCurrent) || !target.equals(expectedTarget)) {
            throw new Rejected("Invocation does not match the approved attempt or checkpoints.");
        }
        if (now.isBefore(issuedAt) || !now.isBefore(expiresAt)) {
            throw new Rejected("Approval is outside its authorized time window.");
        }
    }

    List<String> verifyArtifact(Path path, ClassLoader loader) throws IOException {
        MessageDigest artifact = hasher();
        try (var input = Files.newInputStream(path)) {
            byte[] buffer = new byte[64 * 1024];
            int count;
            while ((count = input.read(buffer)) != -1) {
                artifact.update(buffer, 0, count);
            }
        }
        if (!artifactSha256.equals(hex(artifact.digest()))) {
            throw new Rejected("Packaged artifact digest differs from the approval.");
        }
        List<String> scripts = inventory(path, loader);
        List<String> versions = scripts.stream().map(ReleaseManifest::scriptVersion).toList();
        if ((!current.equals("empty") && !versions.contains(current)) || !versions.contains(target)) {
            throw new Rejected("An approved checkpoint is absent from the packaged migrations.");
        }
        return scripts;
    }

    static List<String> inventory(Path path, ClassLoader loader) throws IOException {
        MessageDigest manifest = hasher();
        try (var jar = new JarFile(path.toFile())) {
            var entries = jar.stream().filter(entry -> entry.getName().startsWith(PACKAGED))
                    .filter(entry -> !List.of(PACKAGED, PACKAGED + "migration/", PACKAGED + "upgrade/")
                            .contains(entry.getName())).toList();
            var files = new java.util.TreeMap<MigrationVersion, String>();
            for (var entry : entries) {
                String relative = entry.getName().substring(PACKAGED.length());
                String file = relative.substring(relative.lastIndexOf('/') + 1);
                if (!relative.equals(resource(file)) || entry.getSize() > 65536) {
                    throw new Rejected("Unexpected packaged resource path or size.");
                }
                var name = MIGRATION.matcher(file);
                if (!name.matches() || entry.isDirectory()) {
                    throw new Rejected("Unexpected entry in the packaged migration directory.");
                }
                String version = name.group(1).replace('_', '.');
                if (files.putIfAbsent(MigrationVersion.fromVersion(version), file) != null) {
                    throw new Rejected("Duplicate packaged migration version.");
                }
            }
            if (files.size() != 27 || !"20261227.05".equals(scriptVersion(files.lastEntry().getValue()))) {
                throw new Rejected("Unexpected packaged migration count or final checkpoint.");
            }
            for (String file : files.values()) {
                byte[] raw;
                try (var input = jar.getInputStream(jar.getJarEntry(PACKAGED + resource(file)))) {
                    raw = input.readAllBytes();
                }
                manifest.update((sha256(raw) + "  src/main/resources/" + RESOURCE + resource(file) + "\n").getBytes(UTF_8));
                var resources = loader.getResources(RESOURCE + resource(file));
                if (!resources.hasMoreElements()) {
                    throw new Rejected("A packaged migration is unavailable on the release classpath.");
                }
                try (var input = resources.nextElement().openStream()) {
                    if (!Arrays.equals(raw, input.readNBytes(raw.length + 1)) || resources.hasMoreElements()) {
                        throw new Rejected("The release classpath contains missing, changed or shadowed migration bytes.");
                    }
                }
            }
            if (!MIGRATIONS_SHA256.equals(hex(manifest.digest()))) {
                throw new Rejected("Packaged migration manifest digest differs from the approved baseline.");
            }
            return List.copyOf(files.values());
        }
    }

    private static String resource(String file) {
        return (file.startsWith("V20261227_") ? "upgrade/" : "migration/") + file;
    }

    private static String scriptVersion(String file) {
        return file.substring(1, file.indexOf("__")).replace('_', '.');
    }

    static Map<String, String> fields(byte[] bytes, String expectedFields) {
        if (bytes.length > MAX_RECORD_BYTES) {
            throw new Rejected("Release record exceeds the allowed size.");
        }
        var values = new HashMap<String, String>();
        var names = List.of(expectedFields.split(" "));
        boolean version = false;
        try (var parser = JSON.createParser(UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString())) {
            if (parser.nextToken() != JsonToken.START_OBJECT) {
                throw new Rejected("Expected a versioned JSON object.");
            }
            while (parser.nextToken() == JsonToken.PROPERTY_NAME) {
                String field = parser.currentName();
                JsonToken value = parser.nextToken();
                if (field.equals("formatVersion")) {
                    version = value == JsonToken.VALUE_NUMBER_INT && parser.getIntValue() == 1;
                    if (!version) {
                        throw new Rejected("Unsupported release record format.");
                    }
                } else {
                    if (!names.contains(field) || value != JsonToken.VALUE_STRING || parser.getString().length() > 256) {
                        throw new Rejected("Unexpected release record field or value type.");
                    }
                    values.put(field, parser.getString());
                }
            }
            if (parser.currentToken() != JsonToken.END_OBJECT || parser.nextToken() != null || !version
                    || values.size() != names.size()) {
                throw new Rejected("Incomplete or malformed release record.");
            }
        } catch (Exception failure) {
            if (failure instanceof Rejected rejected) {
                throw rejected;
            }
            throw new Rejected("Invalid UTF-8 JSON or duplicate release record field.");
        }
        return values;
    }

    static void checkpoints(String current, String target) {
        if (!target.matches("[1-9][0-9]{0,7}(?:\\.[0-9]{2})?")
                || !(current.equals("empty") || current.matches("[1-9][0-9]{0,7}(?:\\.[0-9]{2})?"))
                || (!current.equals("empty") && MigrationVersion.fromVersion(current).compareTo(MigrationVersion.fromVersion(target)) > 0)) {
            throw new Rejected("Use explicit, ordered release checkpoints.");
        }
    }

    static UUID uuid(String text) {
        try {
            var id = UUID.fromString(text);
            if (id.toString().equals(text) && (id.getMostSignificantBits() != 0 || id.getLeastSignificantBits() != 0)) {
                return id;
            }
        } catch (IllegalArgumentException ignored) {
            // Report a fixed error without recording untrusted input.
        }
        throw new Rejected("Invalid release UUID.");
    }

    static Instant timestamp(String value) {
        try {
            var time = Instant.parse(value);
            if (time.toString().equals(value)) {
                return time;
            }
        } catch (DateTimeParseException ignored) {
            // Require a canonical UTC timestamp.
        }
        throw new Rejected("Invalid release timestamp.");
    }

    static String reference(String value) {
        if (!value.matches("[A-Za-z0-9][A-Za-z0-9._:/-]{0,199}")) {
            throw new Rejected("Invalid release evidence reference.");
        }
        return value;
    }

    static String digest(String value) {
        if (!value.matches("[a-f0-9]{64}")) {
            throw new Rejected("Invalid SHA-256 field.");
        }
        return value;
    }

    static String sha256(byte[] bytes) {
        return hex(hasher().digest(bytes));
    }

    private static String hex(byte[] bytes) {
        return HexFormat.of().formatHex(bytes);
    }

    private static MessageDigest hasher() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 unavailable.", unavailable);
        }
    }

    static Rejected reject(String stage, String reason) {
        return new Rejected(stage, reason);
    }

    static final class Rejected extends RuntimeException {
        final String code;

        Rejected(String message) {
            super(message);
            code = null;
        }

        private Rejected(String stage, String reason) {
            super(stage + " " + reason);
            code = getMessage();
        }
    }
}
