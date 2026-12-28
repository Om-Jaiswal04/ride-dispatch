package com.ridedispatch.user.adapter.out.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.RSAKey;
import com.ridedispatch.user.application.AuthProperties;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SigningKeysTest {

    @TempDir
    Path dir;

    private Path writePkcs8(int bits) throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(bits);
        KeyPair pair = generator.generateKeyPair();
        String pem = "-----BEGIN PRIVATE KEY-----\n"
                + Base64.getMimeEncoder(64, "\n".getBytes()).encodeToString(pair.getPrivate().getEncoded())
                + "\n-----END PRIVATE KEY-----\n";
        Path file = dir.resolve("signing-" + bits + ".pem");
        Files.writeString(file, pem);
        return file;
    }

    @Test
    void loadsPkcs8PemWithDeterministicThumbprintKid() throws Exception {
        Path file = writePkcs8(2048);

        RSAKey first = SigningKeys.load(new AuthProperties.SigningKey(file, false));
        RSAKey second = SigningKeys.load(new AuthProperties.SigningKey(file, false));

        assertThat(first.isPrivate()).isTrue();
        assertThat(first.getKeyUse()).isEqualTo(KeyUse.SIGNATURE);
        assertThat(first.getKeyID()).isEqualTo(first.computeThumbprint().toString()).isEqualTo(second.getKeyID());
    }

    @Test
    void configuredKeyWinsOverEphemeral() throws Exception {
        Path file = writePkcs8(2048);
        RSAKey fromFile = SigningKeys.load(new AuthProperties.SigningKey(file, false));
        assertThat(SigningKeys.load(new AuthProperties.SigningKey(file, true)).getKeyID()).isEqualTo(fromFile.getKeyID());
    }

    @Test
    void rejectsKeysShorterThan2048Bits() throws Exception {
        Path file = writePkcs8(1024);
        assertThatIllegalStateException().isThrownBy(() -> SigningKeys.load(new AuthProperties.SigningKey(file, false)))
                .withMessageContaining("2048");
    }

    @Test
    void rejectsNonPemAndGarbage() throws Exception {
        Path notPem = Files.writeString(dir.resolve("x.txt"), "hello");
        Path garbage = Files.writeString(dir.resolve("y.pem"), "-----BEGIN PRIVATE KEY-----\nAAAA\n-----END PRIVATE KEY-----");
        assertThatIllegalStateException().isThrownBy(() -> SigningKeys.load(new AuthProperties.SigningKey(notPem, false)))
                .withMessageContaining("PKCS#8");
        assertThatIllegalStateException().isThrownBy(() -> SigningKeys.load(new AuthProperties.SigningKey(garbage, false)))
                .withMessageContaining("not a valid RSA");
    }

    @Test
    void refusesToStartWithoutAKeyUnlessEphemeralIsExplicit() {
        assertThatIllegalStateException().isThrownBy(() -> SigningKeys.load(new AuthProperties.SigningKey(null, false)))
                .withMessageContaining("No signing key configured");
        RSAKey ephemeral = SigningKeys.load(new AuthProperties.SigningKey(null, true));
        assertThat(ephemeral.isPrivate()).isTrue();
        assertThat(ephemeral.size()).isEqualTo(2048);
    }
}
