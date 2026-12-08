package com.blackn0va.baumeister.dashboard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Sicherheitsschlüssel 2026-12-08: WebAuthn-Prüfung gegen einen Software-Authenticator (wie ein YubiKey). */
class FidoTest {

    static final String RP = "dev01";
    static final String ORIGIN = "https://dev01:8443";
    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder D64 = Base64.getUrlDecoder();

    @TempDir
    Path dir;

    // ---------------------------------------------------------------- Software-Authenticator

    /** CBOR schreiben – nur was der Test braucht (Zahlen, Bytes, Text, Tabellen). */
    static void cbor(ByteArrayOutputStream o, Object v) {
        if (v instanceof Integer i) {
            v = (long) i;
        }
        if (v instanceof Long l) {
            head(o, l >= 0 ? 0 : 1, l >= 0 ? l : -1 - l);
        } else if (v instanceof byte[] b) {
            head(o, 2, b.length);
            o.writeBytes(b);
        } else if (v instanceof String s) {
            byte[] b = s.getBytes(StandardCharsets.UTF_8);
            head(o, 3, b.length);
            o.writeBytes(b);
        } else if (v instanceof Map<?, ?> m) {
            head(o, 5, m.size());
            m.forEach((k, x) -> {
                cbor(o, k);
                cbor(o, x);
            });
        } else {
            throw new IllegalArgumentException(String.valueOf(v));
        }
    }

    private static void head(ByteArrayOutputStream o, int major, long n) {
        if (n < 24) {
            o.write(major << 5 | (int) n);
        } else if (n < 256) {
            o.write(major << 5 | 24);
            o.write((int) n);
        } else {
            o.write(major << 5 | 25);
            o.write((int) (n >> 8));
            o.write((int) n & 0xff);
        }
    }

    static byte[] cbor(Object v) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        cbor(o, v);
        return o.toByteArray();
    }

    /** Ein Schlüssel wie im YubiKey: Kennung, Schlüsselpaar, Zähler. */
    static final class Authenticator {
        final byte[] credId = new byte[32];
        final KeyPair pair;
        final int alg;
        int counter;
        String rp = RP;
        int flags = 0x05; // UP + UV
        boolean withCounter = true; // manche Schlüssel melden immer 0

        Authenticator(int alg) throws Exception {
            new java.security.SecureRandom().nextBytes(credId);
            this.alg = alg;
            if (alg == -7) {
                KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
                g.initialize(new ECGenParameterSpec("secp256r1"));
                pair = g.generateKeyPair();
            } else if (alg == -8) {
                pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
            } else {
                KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
                g.initialize(new ECGenParameterSpec("secp384r1"));
                pair = g.generateKeyPair();
            }
        }

        Map<Object, Object> cose() {
            Map<Object, Object> m = new LinkedHashMap<>();
            if (alg == -8) {
                byte[] enc = pair.getPublic().getEncoded();
                m.put(1L, 1L);
                m.put(3L, -8L);
                m.put(-1L, 6L);
                m.put(-2L, Arrays.copyOfRange(enc, enc.length - 32, enc.length));
            } else {
                ECPublicKey k = (ECPublicKey) pair.getPublic();
                int len = alg == -7 ? 32 : 48;
                m.put(1L, 2L);
                m.put(3L, (long) alg);
                m.put(-1L, alg == -7 ? 1L : 2L);
                m.put(-2L, fixed(k.getW().getAffineX(), len));
                m.put(-3L, fixed(k.getW().getAffineY(), len));
            }
            return m;
        }

        byte[] authData(boolean attested) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            o.writeBytes(Fido.sha256(rp.getBytes(StandardCharsets.UTF_8)));
            o.write(flags | (attested ? 0x40 : 0));
            o.write(counter >>> 24);
            o.write(counter >>> 16);
            o.write(counter >>> 8);
            o.write(counter);
            if (attested) {
                o.writeBytes(new byte[16]); // AAGUID
                o.write(credId.length >> 8);
                o.write(credId.length & 0xff);
                o.writeBytes(credId);
                o.writeBytes(cbor(cose()));
            }
            return o.toByteArray();
        }

        static byte[] clientData(String type, String challenge, String origin) {
            return ("{\"type\":\"" + type + "\",\"challenge\":\"" + challenge + "\",\"origin\":\"" + origin
                    + "\",\"crossOrigin\":false}").getBytes(StandardCharsets.UTF_8);
        }

        /** Registrierung: [id, clientData, attestationObject] als Base64url. */
        String[] create(String challenge, String origin) {
            Map<Object, Object> att = new LinkedHashMap<>();
            att.put("fmt", "none");
            att.put("attStmt", Map.of());
            att.put("authData", authData(true));
            return new String[] {B64.encodeToString(credId), B64.encodeToString(clientData("webauthn.create",
                    challenge, origin)), B64.encodeToString(cbor(att))};
        }

        /** Anmeldung: [id, clientData, authData, signatur]. */
        String[] get(String challenge, String origin) throws Exception {
            if (withCounter) {
                counter++;
            }
            byte[] cd = clientData("webauthn.get", challenge, origin);
            byte[] ad = authData(false);
            Signature s = Signature.getInstance(alg == -8 ? "Ed25519" : "SHA256withECDSA");
            s.initSign(pair.getPrivate());
            s.update(ad);
            s.update(Fido.sha256(cd));
            return new String[] {B64.encodeToString(credId), B64.encodeToString(cd), B64.encodeToString(ad),
                    B64.encodeToString(s.sign())};
        }
    }

    private static byte[] fixed(BigInteger v, int len) {
        byte[] b = v.toByteArray();
        byte[] out = new byte[len];
        int n = Math.min(b.length, len);
        System.arraycopy(b, b.length - n, out, len - n, n);
        return out;
    }

    static String challenge(Map<String, Object> options) {
        return (String) options.get("challenge");
    }

    private Fido fido(TestClock clock) throws Exception {
        return new Fido(dir.resolve("fido.json"), clock, RP, () -> ORIGIN);
    }

    static Fido register(Fido f, Authenticator a, String session) throws Exception {
        String[] r = a.create(challenge(f.startRegistration(session)), ORIGIN);
        f.finishRegistration(session, "YubiKey " + a.alg, r[0], r[1], r[2]);
        return f;
    }

    // ---------------------------------------------------------------- Tests

    @Test
    void registrationAndLoginWorkForEs256AndEd25519() throws Exception {
        TestClock clock = new TestClock(Instant.parse("2026-12-08T20:00:00Z"));
        Fido f = fido(clock);
        for (int alg : List.of(-7, -8)) {
            Authenticator a = new Authenticator(alg);
            register(f, a, "s1");
            String[] g = a.get(challenge(f.startAssertion("anmelden", null)), ORIGIN);
            Fido.Key k = f.finishAssertion("anmelden", null, g[0], g[1], g[2], g[3]);
            assertEquals(1, k.counter());
            assertEquals(clock.millis(), k.lastUsed());
        }
        assertEquals(2, f.keys().size());
        Fido again = fido(clock);
        assertEquals(2, again.keys().size(), "bleibt nach dem Neustart");
        assertFalse(Files.readString(dir.resolve("fido.json")).contains("PRIVATE"), "nur öffentliche Schlüssel");
    }

    @Test
    void everyWebAuthnCheckRejectsItsCase() throws Exception {
        TestClock clock = new TestClock(Instant.parse("2026-12-08T20:00:00Z"));
        Fido f = fido(clock);
        Authenticator a = new Authenticator(-7);
        register(f, a, "s1");

        // Wiedereinspielen: dieselbe Antwort zweimal
        String[] g = a.get(challenge(f.startAssertion("anmelden", null)), ORIGIN);
        f.finishAssertion("anmelden", null, g[0], g[1], g[2], g[3]);
        assertEquals(401, assertThrows(Dashboard.UserError.class,
                () -> f.finishAssertion("anmelden", null, g[0], g[1], g[2], g[3])).status, "Replay");
        // Fremde Herkunft (nachgebaute Seite)
        String[] o = a.get(challenge(f.startAssertion("anmelden", null)), "https://dev01.boese.example");
        assertThrows(Dashboard.UserError.class, () -> f.finishAssertion("anmelden", null, o[0], o[1], o[2], o[3]));
        // Falsche RP-ID im authData
        a.rp = "boese.example";
        String[] rp = a.get(challenge(f.startAssertion("anmelden", null)), ORIGIN);
        assertThrows(Dashboard.UserError.class, () -> f.finishAssertion("anmelden", null, rp[0], rp[1], rp[2], rp[3]));
        a.rp = RP;
        // Ohne User Verification (PIN)
        a.flags = 0x01;
        String[] uv = a.get(challenge(f.startAssertion("anmelden", null)), ORIGIN);
        assertThrows(Dashboard.UserError.class, () -> f.finishAssertion("anmelden", null, uv[0], uv[1], uv[2], uv[3]));
        a.flags = 0x05;
        // Signatur verfälscht
        String[] sig = a.get(challenge(f.startAssertion("anmelden", null)), ORIGIN);
        byte[] s = D64.decode(sig[3]);
        s[s.length - 1] ^= 1;
        String bad = B64.encodeToString(s);
        assertThrows(Dashboard.UserError.class, () -> f.finishAssertion("anmelden", null, sig[0], sig[1], sig[2], bad));
        // Zähler fällt (geklonter Schlüssel)
        a.counter = 0;
        String[] clone = a.get(challenge(f.startAssertion("anmelden", null)), ORIGIN);
        assertThrows(Dashboard.UserError.class,
                () -> f.finishAssertion("anmelden", null, clone[0], clone[1], clone[2], clone[3]));
        a.counter = 50;
        // Challenge einer anderen Sitzung / anderen Art
        String[] other = a.get(challenge(f.startAssertion("bestätigen", "s1")), ORIGIN);
        assertThrows(Dashboard.UserError.class,
                () -> f.finishAssertion("bestätigen", "s2", other[0], other[1], other[2], other[3]));
        String[] kind = a.get(challenge(f.startAssertion("bestätigen", "s1")), ORIGIN);
        assertThrows(Dashboard.UserError.class,
                () -> f.finishAssertion("anmelden", null, kind[0], kind[1], kind[2], kind[3]));
        // Abgelaufen
        String late = challenge(f.startAssertion("anmelden", null));
        clock.advance(Duration.ofMillis(Fido.CHALLENGE_MS + 1));
        String[] exp = a.get(late, ORIGIN);
        assertThrows(Dashboard.UserError.class, () -> f.finishAssertion("anmelden", null, exp[0], exp[1], exp[2], exp[3]));
        // Unbekannter Schlüssel
        Authenticator stranger = new Authenticator(-7);
        String[] u = stranger.get(challenge(f.startAssertion("anmelden", null)), ORIGIN);
        assertThrows(Dashboard.UserError.class, () -> f.finishAssertion("anmelden", null, u[0], u[1], u[2], u[3]));
        // Nach alldem geht es mit der richtigen Antwort weiter
        String[] ok = a.get(challenge(f.startAssertion("anmelden", null)), ORIGIN);
        assertEquals(a.counter, f.finishAssertion("anmelden", null, ok[0], ok[1], ok[2], ok[3]).counter());
    }

    @Test
    void optionsAskForAHardwareKeyAndRememberItsTransports() throws Exception {
        TestClock clock = new TestClock(Instant.parse("2026-12-08T20:00:00Z"));
        Fido f = fido(clock);
        Map<String, Object> o = f.startRegistration("s1");
        assertEquals("cross-platform", ((Map<?, ?>) o.get("authenticatorSelection")).get("authenticatorAttachment"),
                "sonst fängt ein Passwortmanager (Keeper) die Anfrage ab");
        assertEquals(List.of("security-key"), o.get("hints"));
        Authenticator a = new Authenticator(-7);
        String[] r = a.create(challenge(o), ORIGIN);
        f.finishRegistration("s1", "YubiKey", r[0], r[1], r[2], "usb,nfc,erfunden");
        Map<String, Object> get = fido(clock).startAssertion("anmelden", null);
        assertEquals(List.of("security-key"), get.get("hints"));
        assertEquals(List.of("usb", "nfc"), ((Map<?, ?>) ((List<?>) get.get("allowCredentials")).get(0))
                .get("transports"), "nach dem Neustart noch da, Unbekanntes verworfen");
    }

    @Test
    void challengeCountsOnceEvenForKeysWithoutCounter() throws Exception {
        // Ohne Zähler (immer 0) fängt nur die einmalige Challenge eine wiedereingespielte Antwort ab.
        Fido f = fido(new TestClock(Instant.parse("2026-12-08T20:00:00Z")));
        Authenticator a = new Authenticator(-8);
        a.withCounter = false;
        register(f, a, "s1");
        String[] g = a.get(challenge(f.startAssertion("anmelden", null)), ORIGIN);
        assertEquals(0, f.finishAssertion("anmelden", null, g[0], g[1], g[2], g[3]).counter());
        assertThrows(Dashboard.UserError.class, () -> f.finishAssertion("anmelden", null, g[0], g[1], g[2], g[3]),
                "Replay ohne Zähler");
    }

    @Test
    void registrationRejectsForeignSessionsUnknownAlgorithmsAndDuplicates() throws Exception {
        Fido f = fido(new TestClock(Instant.parse("2026-12-08T20:00:00Z")));
        Authenticator a = new Authenticator(-7);
        String[] r = a.create(challenge(f.startRegistration("s1")), ORIGIN);
        assertThrows(Dashboard.UserError.class, () -> f.finishRegistration("s2", "YubiKey", r[0], r[1], r[2]),
                "Challenge gehört einer anderen Sitzung");
        Authenticator p384 = new Authenticator(-35);
        String[] q = p384.create(challenge(f.startRegistration("s1")), ORIGIN);
        assertThrows(Dashboard.UserError.class, () -> f.finishRegistration("s1", "P-384", q[0], q[1], q[2]),
                "nur ES256, EdDSA, RS256");
        String[] noUv;
        a.flags = 0x01;
        noUv = a.create(challenge(f.startRegistration("s1")), ORIGIN);
        String[] nu = noUv;
        assertThrows(Dashboard.UserError.class, () -> f.finishRegistration("s1", "ohne PIN", nu[0], nu[1], nu[2]));
        a.flags = 0x05;
        register(f, a, "s1");
        String[] dup = a.create(challenge(f.startRegistration("s1")), ORIGIN);
        assertThrows(Dashboard.UserError.class, () -> f.finishRegistration("s1", "doppelt", dup[0], dup[1], dup[2]));
        assertThrows(Dashboard.UserError.class, () -> f.finishRegistration("s1", "<script>", "x", "x", "x"),
                "Name geprüft");
        assertEquals(1, f.keys().size());
    }

    @Test
    void keyOnlyModeCannotLockYouOutAndBrokenFileStopsTheStart() throws Exception {
        Fido f = fido(new TestClock(Instant.parse("2026-12-08T20:00:00Z")));
        assertThrows(Dashboard.UserError.class, () -> f.setKeyOnly(true), "ohne Schlüssel nicht");
        Authenticator a = new Authenticator(-7);
        register(f, a, "s1");
        f.setKeyOnly(true);
        assertTrue(f.keyOnly());
        String id = (String) f.keys().get(0).get("id");
        assertEquals(409, assertThrows(Dashboard.UserError.class, () -> f.remove(id)).status, "letzter Schlüssel");
        assertTrue(fido(new TestClock(Instant.EPOCH)).keyOnly(), "bleibt nach dem Neustart");
        Files.writeString(dir.resolve("fido.json"), "{kaputt");
        assertThrows(java.io.IOException.class, () -> fido(new TestClock(Instant.EPOCH)),
                "kaputte Datei: nicht still mit Passwort weitermachen");
    }

    @Test
    void cborReaderRefusesWhatItDoesNotKnow() {
        assertEquals(Map.of(1L, -7L), Cbor.decode(cbor(Map.of(1, -7))));
        assertThrows(IllegalArgumentException.class, () -> Cbor.decode(new byte[] {(byte) 0x9f, 0x01, (byte) 0xff}),
                "unbestimmte Länge");
        assertThrows(IllegalArgumentException.class, () -> Cbor.decode(new byte[] {0x01, 0x02}), "Daten dahinter");
        assertThrows(IllegalArgumentException.class, () -> Cbor.decode(new byte[] {0x5a, 0x7f, 0, 0, 0}),
                "Länge über das Ende");
        byte[] deep = new byte[20];
        Arrays.fill(deep, (byte) 0x81);
        assertThrows(IllegalArgumentException.class, () -> Cbor.decode(deep), "zu tief");
        assertThrows(IllegalArgumentException.class, () -> Cbor.decode(new byte[] {(byte) 0xc1, 0x00}), "Tag");
    }

    @Test
    void ipAddressesAreNoRelyingPartyName() {
        assertEquals("dev01", DashboardConfig.fidoName("DEV01"));
        assertEquals("", DashboardConfig.fidoName(""));
        assertThrows(IllegalArgumentException.class, () -> DashboardConfig.fidoName("192.0.2.47"));
        assertThrows(IllegalArgumentException.class, () -> DashboardConfig.fidoName("dev01:8443"));
    }
}
