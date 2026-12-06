package com.blackn0va.baumeister.dashboard;

import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.spec.KeySpec;
import java.util.Arrays;
import java.util.Base64;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/**
 * Passwort-Hash für den einen Zugang des Dashboards: PBKDF2-HMAC-SHA256 mit 600 000 Runden und 16 Byte Salz
 * (OWASP Password Storage Cheat Sheet 2023, ASVS V2.4.1/V2.4.5). Format einer Zeile:
 * {@code pbkdf2-sha256$<runden>$<salz b64>$<hash b64>}.
 *
 * Warum PBKDF2 und nicht Argon2/bcrypt: Beides fehlt im JDK, und eine Bibliothek wäre die erste Laufzeitabhängigkeit.
 * PBKDF2 mit dieser Rundenzahl ist für einen einzelnen Zugang im Heimnetz ausreichend; das Raten bremst zusätzlich
 * {@link LoginThrottle}. Kosten auf dem Server: gemessen in Gedaechtnis.md (Celeron J4125).
 *
 * Fail-closed: Eine kaputte oder fremde Zeile prüft nie erfolgreich. Weniger als {@link #MIN_ITERATIONS} Runden lehnt
 * die Prüfung ab – sonst könnte eine manipulierte Zugangsdatei mit „1 Runde“ das Raten verbilligen.
 *
 * Threads: zustandslos. Fehler: {@link IllegalStateException}, wenn das JDK PBKDF2 nicht kennt (dann läuft nichts).
 */
final class Passwords {

    static final int ITERATIONS = 600_000;
    static final int MIN_ITERATIONS = 100_000;
    /** Kürzestes Passwort, das das Dashboard beim Ändern annimmt (ASVS V2.1.1: mindestens 12 Zeichen). */
    static final int MIN_LENGTH = 12;
    /** Längstes Passwort: ASVS V2.1.2 verlangt mindestens 64 erlaubte Zeichen, mehr ist nur Rechenlast. */
    static final int MAX_LENGTH = 128;
    private static final String PREFIX = "pbkdf2-sha256";
    private static final SecureRandom RANDOM = new SecureRandom();

    private Passwords() {
    }

    static String hash(char[] password) {
        return hash(password, ITERATIONS);
    }

    static String hash(char[] password, int iterations) {
        byte[] salt = new byte[16];
        RANDOM.nextBytes(salt);
        byte[] h = derive(password, salt, iterations);
        Base64.Encoder enc = Base64.getEncoder().withoutPadding();
        return PREFIX + "$" + iterations + "$" + enc.encodeToString(salt) + "$" + enc.encodeToString(h);
    }

    /** true nur, wenn die Zeile gültig ist und das Passwort passt; Vergleich in konstanter Zeit. */
    static boolean verify(char[] password, String stored) {
        if (stored == null || password == null || password.length == 0 || password.length > MAX_LENGTH) {
            return false;
        }
        String[] parts = stored.strip().split("\\$", -1);
        if (parts.length != 4 || !parts[0].equals(PREFIX)) {
            return false;
        }
        int iterations;
        byte[] salt;
        byte[] expected;
        try {
            iterations = Integer.parseInt(parts[1]);
            Base64.Decoder dec = Base64.getDecoder();
            salt = dec.decode(parts[2]);
            expected = dec.decode(parts[3]);
        } catch (IllegalArgumentException e) {
            // Kaputte Zahl oder kaputtes Base64: ungültige Zeile, also kein Treffer (fail-closed).
            return false;
        }
        if (iterations < MIN_ITERATIONS || iterations > 10_000_000 || salt.length < 16 || expected.length != 32) {
            return false;
        }
        byte[] actual = derive(password, salt, iterations);
        return MessageDigest.isEqual(actual, expected);
    }

    private static byte[] derive(char[] password, byte[] salt, int iterations) {
        KeySpec spec = new PBEKeySpec(password, salt, iterations, 256);
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("PBKDF2WithHmacSHA256 fehlt im JDK", e);
        } finally {
            ((PBEKeySpec) spec).clearPassword();
        }
    }

    /** Passwortregel beim Ändern; leer = in Ordnung, sonst der deutsche Grund. */
    static String problem(char[] password) {
        if (password.length < MIN_LENGTH) {
            return "Das Passwort braucht mindestens " + MIN_LENGTH + " Zeichen.";
        }
        if (password.length > MAX_LENGTH) {
            return "Das Passwort darf höchstens " + MAX_LENGTH + " Zeichen haben.";
        }
        char first = password[0];
        boolean same = true;
        for (char c : password) {
            same &= c == first;
        }
        if (same) {
            return "Das Passwort besteht nur aus einem Zeichen.";
        }
        return "";
    }

    static void wipe(char[] chars) {
        if (chars != null) {
            Arrays.fill(chars, '\0');
        }
    }
}
