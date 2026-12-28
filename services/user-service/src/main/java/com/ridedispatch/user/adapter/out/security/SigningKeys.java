package com.ridedispatch.user.adapter.out.security;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.RSAKey;
import com.ridedispatch.user.application.AuthProperties;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAPublicKeySpec;
import java.util.Base64;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Loads the RS256 signing key. The key id ({@code kid}) is the RFC 7638 thumbprint of the public key, so it is
 * deterministic: every instance loading the same key advertises the same {@code kid}, and a new key automatically
 * gets a new one (which is what lets resource servers detect rotation).
 */
public final class SigningKeys {

    private static final Logger log = LoggerFactory.getLogger(SigningKeys.class);
    private static final String PEM_HEADER = "-----BEGIN PRIVATE KEY-----";
    private static final String PEM_FOOTER = "-----END PRIVATE KEY-----";

    private SigningKeys() {
    }

    public static RSAKey load(AuthProperties.SigningKey config) {
        Path path = config.privateKeyPath();
        if (path != null) {
            return fromPkcs8Pem(path);
        }
        if (config.ephemeral()) {
            log.warn("Using an EPHEMERAL signing key: tokens become invalid on restart and cannot be validated by "
                    + "other instances. Configure rd.auth.signing-key.private-key-path for anything but local dev.");
            return generate();
        }
        throw new IllegalStateException("No signing key configured: set rd.auth.signing-key.private-key-path "
                + "(PKCS#8 PEM), or rd.auth.signing-key.ephemeral=true for local development only");
    }

    static RSAKey fromPkcs8Pem(Path path) {
        String pem;
        try {
            pem = Files.readString(path, StandardCharsets.US_ASCII);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read signing key " + path, e);
        }
        int start = pem.indexOf(PEM_HEADER);
        int end = pem.indexOf(PEM_FOOTER);
        if (start < 0 || end < start) {
            throw new IllegalStateException("Signing key " + path + " is not a PKCS#8 PEM ('" + PEM_HEADER + "')");
        }
        String base64 = pem.substring(start + PEM_HEADER.length(), end).replaceAll("\\s", "");
        try {
            KeyFactory factory = KeyFactory.getInstance("RSA");
            RSAPrivateCrtKey privateKey = (RSAPrivateCrtKey) factory.generatePrivate(
                    new PKCS8EncodedKeySpec(Base64.getDecoder().decode(base64)));
            RSAPublicKey publicKey = (RSAPublicKey) factory.generatePublic(
                    new RSAPublicKeySpec(privateKey.getModulus(), privateKey.getPublicExponent()));
            if (publicKey.getModulus().bitLength() < 2048) {
                throw new IllegalStateException("Signing key must be at least 2048 bits");
            }
            return withThumbprintKid(new RSAKey.Builder(publicKey).privateKey(privateKey));
        } catch (GeneralSecurityException | IllegalArgumentException | ClassCastException e) {
            throw new IllegalStateException("Signing key " + path + " is not a valid RSA PKCS#8 key", e);
        }
    }

    static RSAKey generate() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            KeyPair pair = generator.generateKeyPair();
            return withThumbprintKid(new RSAKey.Builder((RSAPublicKey) pair.getPublic())
                    .privateKey((RSAPrivateCrtKey) pair.getPrivate()));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static RSAKey withThumbprintKid(RSAKey.Builder builder) {
        try {
            RSAKey key = builder.keyUse(KeyUse.SIGNATURE).build();
            return new RSAKey.Builder(key).keyID(key.computeThumbprint().toString()).build();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }
}
