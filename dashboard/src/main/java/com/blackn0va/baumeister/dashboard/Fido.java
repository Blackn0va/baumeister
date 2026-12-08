package com.blackn0va.baumeister.dashboard;

import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.AlgorithmParameters;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;
import java.security.spec.RSAPublicKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.logging.Logger;
import java.util.regex.Pattern;

/**
 * Anmeldung und Bestätigung mit Sicherheitsschlüssel (YubiKey, FIDO2/WebAuthn Level 2), 2026-12-08.
 *
 * Vorher gab es nur das Passwort (plus „Gerät merken“). Ein FIDO2-Schlüssel ist phishing-fest: Die Signatur gilt nur
 * für genau diesen Namen (RP-ID) und diese Herkunft, ein Nachbau der Seite bekommt nichts Brauchbares (ASVS 4.0.3
 * V2.7/V2.8, „multi-factor cryptographic authenticator“). Verlangt wird immer User Verification – beim YubiKey PIN
 * und Berührung –, damit ist der Schlüssel allein schon zwei Faktoren (Besitz + Wissen).
 *
 * Geprüft wird nach WebAuthn L2 §7.1 (Registrierung) und §7.2 (Anmeldung):
 * clientDataJSON (type, challenge einmalig und ≤ 2 min alt, origin genau unsere, crossOrigin nicht true),
 * authenticatorData (rpIdHash = SHA-256(RP-ID), Flags UP und UV, bei Registrierung AT), Signatur über
 * authenticatorData ‖ SHA-256(clientDataJSON) mit dem gespeicherten Schlüssel, Signaturzähler steigt (sonst Klon).
 * Attestation wird NICHT geprüft („none“): Registrieren geht nur in einer frisch bestätigten Sitzung, damit ist klar,
 * wessen Schlüssel es ist – welches Modell, ist egal. Wer Attestation verlangt, braucht die FIDO-Metadaten (MDS).
 *
 * Algorithmen: ES256 (-7, YubiKey-Standard), EdDSA/Ed25519 (-8), RS256 (-257, ≥ 2048 Bit) – alle im JDK.
 * RP-ID ist ein Name (dev01), keine IP: Browser verweigern WebAuthn auf IP-Adressen und bei Zertifikatsfehlern.
 *
 * Gespeichert in fido.json (0600) im Zustandsordner: öffentliche Schlüssel, Zähler, Namen – kein Geheimnis.
 * Wiederherstellung, falls alle Schlüssel weg sind und „nur Schlüssel“ an ist: als root fido.json löschen
 * (siehe README).
 *
 * Threads: synchronized auf dem Objekt. Fehler: Dashboard.UserError mit deutschem Text; der genaue Grund einer
 * gescheiterten Prüfung steht nur im Log, nach außen „Schlüssel nicht akzeptiert“ (kein Orakel).
 */
final class Fido {

    static final Pattern RP_ID = Pattern.compile("[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]{0,61}"
            + "[a-z0-9])?)*");
    static final long CHALLENGE_MS = 120_000;
    static final int MAX_KEYS = 10;
    static final int MAX_PENDING = 100;
    static final List<Integer> ALGS = List.of(-7, -8, -257);
    static final List<String> TRANSPORTS = List.of("usb", "nfc", "ble", "smart-card", "hybrid", "internal");
    private static final int FLAG_UP = 0x01;
    private static final int FLAG_UV = 0x04;
    private static final int FLAG_AT = 0x40;
    private static final Pattern NAME = Pattern.compile("[\\p{L}\\p{N} ._()+-]{1,40}");
    private static final Logger LOG = Logger.getLogger("dashboard");
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder D64 = Base64.getUrlDecoder();

    /** Ein registrierter Schlüssel. {@code key}: X.509-kodierter öffentlicher Schlüssel, Base64url. */
    record Key(String id, String name, int alg, String key, long counter, long created, long lastUsed, String aaguid,
            List<String> transports) {
        Map<String, Object> describe() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", id);
            m.put("name", name);
            m.put("algorithmus", switch (alg) {
                case -7 -> "ES256";
                case -8 -> "EdDSA";
                default -> "RS256";
            });
            m.put("zähler", counter);
            m.put("erstellt_ms", created);
            m.put("zuletzt_ms", lastUsed);
            m.put("aaguid", aaguid);
            m.put("wege", transports);
            return m;
        }
    }

    private record Pending(String kind, String session, long expires) {
    }

    private final Path file;
    private final Clock clock;
    private final String rpId;
    private final Supplier<String> origin;
    private final Map<String, Pending> pending = new LinkedHashMap<>();
    private final List<Key> keys = new ArrayList<>();
    private String userId;
    private boolean keyOnly;

    Fido(Path file, Clock clock, String rpId, Supplier<String> origin) throws IOException {
        this.file = file;
        this.clock = clock;
        this.rpId = rpId == null ? "" : rpId;
        this.origin = origin;
        load();
    }

    boolean available() {
        return !rpId.isEmpty();
    }

    String rpId() {
        return rpId;
    }

    synchronized boolean hasKeys() {
        return !keys.isEmpty();
    }

    /** Passwort-Anmeldung gesperrt? Nur wirksam, solange es Schlüssel gibt (sonst sperrte man sich aus). */
    synchronized boolean keyOnly() {
        return keyOnly && !keys.isEmpty();
    }

    synchronized List<Map<String, Object>> keys() {
        return keys.stream().map(Key::describe).toList();
    }

    // ---------------------------------------------------------------- Zeremonien

    /** Optionen für navigator.credentials.create(); Binärwerte als Base64url (die Seite wandelt sie). */
    synchronized Map<String, Object> startRegistration(String session) throws Dashboard.UserError {
        requireAvailable();
        if (keys.size() >= MAX_KEYS) {
            throw new Dashboard.UserError(409, "Höchstens " + MAX_KEYS + " Schlüssel.");
        }
        Map<String, Object> o = new LinkedHashMap<>();
        o.put("challenge", challenge("registrieren", session));
        o.put("rp", Map.of("id", rpId, "name", "Server-Dashboard " + rpId));
        o.put("user", Map.of("id", userId, "name", "admin@" + rpId, "displayName", "Admin " + rpId));
        List<Object> params = new ArrayList<>();
        for (int alg : ALGS) {
            params.add(Map.of("type", "public-key", "alg", alg));
        }
        o.put("pubKeyCredParams", params);
        o.put("timeout", CHALLENGE_MS);
        o.put("attestation", "none");
        // cross-platform + hints security-key (2026-12-08): Ohne das fing Keeper (Browser-Erweiterung) die Anfrage ab
        // und legte einen Passkey im Tresor an – der YubiKey kam gar nicht zum Zug (vom Nutzer gemeldet). Wer das
        // zurückdreht, bekommt wieder Passkeys aus Passwortmanagern oder Windows Hello statt Hardware-Schlüsseln.
        o.put("authenticatorSelection", Map.of("userVerification", "required", "residentKey", "discouraged",
                "authenticatorAttachment", "cross-platform"));
        o.put("hints", List.of("security-key"));
        o.put("excludeCredentials", descriptors());
        return o;
    }

    synchronized Map<String, Object> finishRegistration(String session, String name, String id, String clientData,
            String attestation) throws Dashboard.UserError, IOException {
        return finishRegistration(session, name, id, clientData, attestation, "");
    }

    /** {@code transports}: getTransports() des Browsers, kommagetrennt; Unbekanntes fällt weg. */
    synchronized Map<String, Object> finishRegistration(String session, String name, String id, String clientData,
            String attestation, String transports) throws Dashboard.UserError, IOException {
        requireAvailable();
        String n = name == null ? "" : name.strip();
        if (!NAME.matcher(n).matches()) {
            throw new Dashboard.UserError(400, "Name 1–40 Zeichen (Buchstaben, Ziffern, Leerzeichen, . _ ( ) + -).");
        }
        try {
            byte[] cd = decode(clientData);
            checkClientData(cd, "webauthn.create", "registrieren", session);
            Object att = Cbor.decode(decode(attestation));
            if (!(att instanceof Map<?, ?> m) || !(m.get("authData") instanceof byte[] authData)) {
                throw new Refused("attestationObject ohne authData");
            }
            int flags = checkAuthData(authData);
            if ((flags & FLAG_AT) == 0 || authData.length < 55) {
                throw new Refused("keine Schlüsseldaten (AT)");
            }
            long counter = counter(authData);
            String aaguid = HexFormat.of().formatHex(authData, 37, 53);
            int idLen = ((authData[53] & 0xff) << 8) | (authData[54] & 0xff);
            if (idLen < 16 || idLen > 1023 || 55 + idLen > authData.length) {
                throw new Refused("Kennungslänge " + idLen);
            }
            byte[] credId = Arrays.copyOfRange(authData, 55, 55 + idLen);
            if (!Arrays.equals(credId, decode(id))) {
                throw new Refused("Kennung passt nicht zu authData");
            }
            String credB64 = B64.encodeToString(credId);
            if (keys.stream().anyMatch(k -> k.id().equals(credB64))) {
                throw new Refused("Schlüssel schon registriert");
            }
            Cbor c = new Cbor(authData, 55 + idLen);
            Object cose = c.next();
            if (c.position() != authData.length && (flags & 0x80) == 0) {
                throw new Refused("Daten hinter dem Schlüssel ohne ED-Flag");
            }
            if (!(cose instanceof Map<?, ?> coseMap)) {
                throw new Refused("COSE-Schlüssel ist keine Tabelle");
            }
            int alg = (int) num(coseMap.get(3L));
            PublicKey pk = coseKey(coseMap);
            List<String> ways = new ArrayList<>();
            for (String w : (transports == null ? "" : transports).split(",")) {
                if (TRANSPORTS.contains(w.strip()) && !ways.contains(w.strip())) {
                    ways.add(w.strip());
                }
            }
            Key k = new Key(credB64, n, alg, B64.encodeToString(pk.getEncoded()), counter, clock.millis(), 0, aaguid,
                    List.copyOf(ways));
            keys.add(k);
            save();
            LOG.info("dashboard | fido_registriert | name=" + n + " alg=" + alg + " aaguid=" + aaguid);
            return k.describe();
        } catch (Refused | IllegalArgumentException | GeneralSecurityException e) {
            LOG.warning("dashboard | fido_registrierung_abgelehnt | grund=" + e.getMessage());
            throw new Dashboard.UserError(400, "Schlüssel nicht akzeptiert – bitte erneut versuchen.");
        }
    }

    /** kind: anmelden (ohne Sitzung) oder bestätigen (an die Sitzung gebunden). */
    synchronized Map<String, Object> startAssertion(String kind, String session) throws Dashboard.UserError {
        requireAvailable();
        if (keys.isEmpty()) {
            throw new Dashboard.UserError(409, "Noch kein Sicherheitsschlüssel registriert.");
        }
        Map<String, Object> o = new LinkedHashMap<>();
        o.put("challenge", challenge(kind, session));
        o.put("rpId", rpId);
        o.put("timeout", CHALLENGE_MS);
        o.put("userVerification", "required");
        o.put("allowCredentials", descriptors());
        o.put("hints", List.of("security-key"));
        return o;
    }

    synchronized Key finishAssertion(String kind, String session, String id, String clientData, String authDataB64,
            String signature) throws Dashboard.UserError, IOException {
        requireAvailable();
        try {
            byte[] cd = decode(clientData);
            // Erst die Challenge verbrauchen (auch wenn danach etwas scheitert): Jede Challenge gilt genau einmal.
            checkClientData(cd, "webauthn.get", kind, session);
            String credId = B64.encodeToString(decode(id));
            int idx = -1;
            for (int i = 0; i < keys.size(); i++) {
                if (keys.get(i).id().equals(credId)) {
                    idx = i;
                }
            }
            if (idx < 0) {
                throw new Refused("unbekannter Schlüssel");
            }
            Key k = keys.get(idx);
            byte[] authData = decode(authDataB64);
            checkAuthData(authData);
            long counter = counter(authData);
            byte[] signed = concat(authData, sha256(cd));
            Signature s = Signature.getInstance(switch (k.alg()) {
                case -7 -> "SHA256withECDSA";
                case -8 -> "Ed25519";
                default -> "SHA256withRSA";
            });
            String family = k.alg() == -7 ? "EC" : k.alg() == -8 ? "Ed25519" : "RSA";
            s.initVerify(KeyFactory.getInstance(family).generatePublic(new X509EncodedKeySpec(decode(k.key()))));
            s.update(signed);
            if (!s.verify(decode(signature))) {
                throw new Refused("Signatur falsch");
            }
            // Zähler: Beide 0 = Schlüssel ohne Zähler (erlaubt). Sonst muss er steigen – sonst gibt es eine Kopie
            // des Schlüssels (WebAuthn §7.2 Schritt 21).
            if ((counter != 0 || k.counter() != 0) && counter <= k.counter()) {
                throw new Refused("Zähler gefallen " + k.counter() + " → " + counter + " (Klon?)");
            }
            Key upd = new Key(k.id(), k.name(), k.alg(), k.key(), counter, k.created(), clock.millis(), k.aaguid(),
                    k.transports());
            keys.set(idx, upd);
            save();
            return upd;
        } catch (Refused | IllegalArgumentException | GeneralSecurityException e) {
            LOG.warning("dashboard | fido_abgelehnt | art=" + kind + " grund=" + e.getMessage());
            throw new Dashboard.UserError(401, "Schlüssel nicht akzeptiert.");
        }
    }

    // ---------------------------------------------------------------- Verwaltung

    synchronized boolean remove(String id) throws Dashboard.UserError, IOException {
        if (keyOnly && keys.size() == 1 && keys.get(0).id().equals(id)) {
            throw new Dashboard.UserError(409, "Das ist der letzte Schlüssel und die Passwort-Anmeldung ist gesperrt – "
                    + "erst die Passwort-Anmeldung wieder erlauben.");
        }
        boolean r = keys.removeIf(k -> k.id().equals(id));
        if (r) {
            save();
            LOG.info("dashboard | fido_entfernt");
        }
        return r;
    }

    synchronized void setKeyOnly(boolean on) throws Dashboard.UserError, IOException {
        if (on && keys.isEmpty()) {
            throw new Dashboard.UserError(409, "Erst einen Sicherheitsschlüssel registrieren.");
        }
        keyOnly = on;
        save();
        LOG.info("dashboard | fido_nur_schlüssel | an=" + on);
    }

    // ---------------------------------------------------------------- Prüfungen

    /** Fachlicher Ablehnungsgrund (nur fürs Log). */
    static final class Refused extends Exception {
        Refused(String message) {
            super(message, null, false, false);
        }
    }

    private void checkClientData(byte[] cd, String type, String kind, String session) throws Refused {
        Json.Value v;
        try {
            v = Json.parse(new String(cd, StandardCharsets.UTF_8), 4);
        } catch (Json.JsonException e) {
            throw new Refused("clientDataJSON unlesbar");
        }
        if (!(v instanceof Json.Obj o) || !(o.get("type") instanceof Json.Str t) || !(o.get("challenge")
                instanceof Json.Str ch) || !(o.get("origin") instanceof Json.Str or)) {
            throw new Refused("clientDataJSON unvollständig");
        }
        Pending p = pending.remove(ch.value());
        long now = clock.millis();
        if (p == null || p.expires() < now || !p.kind().equals(kind) || !java.util.Objects.equals(p.session(), session)) {
            throw new Refused("Challenge unbekannt, abgelaufen oder fremd");
        }
        if (!t.value().equals(type)) {
            throw new Refused("type " + t.value());
        }
        if (!or.value().equals(origin.get())) {
            throw new Refused("origin " + or.value() + " statt " + origin.get());
        }
        if (o.get("crossOrigin") instanceof Json.Bool b && b.value()) {
            throw new Refused("crossOrigin");
        }
    }

    private int checkAuthData(byte[] a) throws Refused {
        if (a.length < 37) {
            throw new Refused("authData zu kurz");
        }
        if (!MessageDigest.isEqual(Arrays.copyOfRange(a, 0, 32), sha256(rpId.getBytes(StandardCharsets.UTF_8)))) {
            throw new Refused("rpIdHash passt nicht");
        }
        int flags = a[32] & 0xff;
        if ((flags & FLAG_UP) == 0 || (flags & FLAG_UV) == 0) {
            throw new Refused("UP/UV fehlt (Flags " + flags + ")");
        }
        return flags;
    }

    private static long counter(byte[] a) {
        return ((a[33] & 0xffL) << 24) | ((a[34] & 0xffL) << 16) | ((a[35] & 0xffL) << 8) | (a[36] & 0xffL);
    }

    /** COSE_Key (RFC 9053) → JDK-Schlüssel. Nur die drei erlaubten Algorithmen mit passenden Parametern. */
    static PublicKey coseKey(Map<?, ?> m) throws Refused, GeneralSecurityException {
        long kty = num(m.get(1L));
        long alg = num(m.get(3L));
        if (kty == 2 && alg == -7) {
            if (num(m.get(-1L)) != 1 || !(m.get(-2L) instanceof byte[] x) || !(m.get(-3L) instanceof byte[] y)
                    || x.length != 32 || y.length != 32) {
                throw new Refused("EC2-Schlüssel nicht P-256");
            }
            AlgorithmParameters ap = AlgorithmParameters.getInstance("EC");
            ap.init(new ECGenParameterSpec("secp256r1"));
            ECParameterSpec spec = ap.getParameterSpec(ECParameterSpec.class);
            return KeyFactory.getInstance("EC").generatePublic(new ECPublicKeySpec(
                    new ECPoint(new BigInteger(1, x), new BigInteger(1, y)), spec));
        }
        if (kty == 1 && alg == -8) {
            if (num(m.get(-1L)) != 6 || !(m.get(-2L) instanceof byte[] x) || x.length != 32) {
                throw new Refused("OKP-Schlüssel nicht Ed25519");
            }
            byte[] prefix = HexFormat.of().parseHex("302a300506032b6570032100");
            return KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(concat(prefix, x)));
        }
        if (kty == 3 && alg == -257) {
            if (!(m.get(-1L) instanceof byte[] n) || !(m.get(-2L) instanceof byte[] e)) {
                throw new Refused("RSA-Schlüssel unvollständig");
            }
            PublicKey k = KeyFactory.getInstance("RSA").generatePublic(new RSAPublicKeySpec(new BigInteger(1, n),
                    new BigInteger(1, e)));
            if (((RSAPublicKey) k).getModulus().bitLength() < 2048) {
                throw new Refused("RSA unter 2048 Bit");
            }
            return k;
        }
        throw new Refused("Algorithmus kty=" + kty + " alg=" + alg + " nicht erlaubt");
    }

    private static long num(Object o) throws Refused {
        if (o instanceof Long l) {
            return l;
        }
        throw new Refused("Zahl erwartet");
    }

    // ---------------------------------------------------------------- Hilfen

    private String challenge(String kind, String session) {
        long now = clock.millis();
        pending.values().removeIf(p -> p.expires() < now);
        // Begrenzt: Unangemeldete können Anmelde-Challenges anfordern; ohne Grenze wüchse die Tabelle beliebig.
        Iterator<String> it = pending.keySet().iterator();
        while (pending.size() >= MAX_PENDING && it.hasNext()) {
            it.next();
            it.remove();
        }
        byte[] b = new byte[32];
        RANDOM.nextBytes(b);
        String c = B64.encodeToString(b);
        pending.put(c, new Pending(kind, session, now + CHALLENGE_MS));
        return c;
    }

    private List<Object> descriptors() {
        List<Object> l = new ArrayList<>();
        for (Key k : keys) {
            l.add(k.transports().isEmpty() ? Map.of("type", "public-key", "id", k.id())
                    : Map.of("type", "public-key", "id", k.id(), "transports", k.transports()));
        }
        return l;
    }

    private void requireAvailable() throws Dashboard.UserError {
        if (!available()) {
            throw new Dashboard.UserError(503, "Sicherheitsschlüssel sind nicht eingerichtet (fido.name fehlt).");
        }
    }

    private static byte[] decode(String s) {
        if (s == null || s.length() > 16_384) {
            throw new IllegalArgumentException("Base64url fehlt oder zu lang");
        }
        return D64.decode(s);
    }

    static byte[] sha256(byte[] b) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(b);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 fehlt im JDK", e);
        }
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] r = Arrays.copyOf(a, a.length + b.length);
        System.arraycopy(b, 0, r, a.length, b.length);
        return r;
    }

    private void load() throws IOException {
        if (!Files.exists(file)) {
            byte[] u = new byte[16];
            RANDOM.nextBytes(u);
            userId = B64.encodeToString(u);
            return;
        }
        try {
            Json.Obj o = (Json.Obj) Json.parse(Files.readString(file, StandardCharsets.UTF_8), 8);
            userId = ((Json.Str) o.get("benutzer")).value();
            keyOnly = o.get("nur_schlüssel") instanceof Json.Bool b && b.value();
            if (o.get("schlüssel") instanceof Json.Arr a) {
                for (Json.Value v : a.items()) {
                    Json.Obj k = (Json.Obj) v;
                    List<String> ways = new ArrayList<>();
                    if (k.get("wege") instanceof Json.Arr w) {
                        for (Json.Value x : w.items()) {
                            if (x instanceof Json.Str s && TRANSPORTS.contains(s.value())) {
                                ways.add(s.value());
                            }
                        }
                    }
                    keys.add(new Key(str(k, "id"), str(k, "name"), (int) lng(k, "alg"), str(k, "schlüssel"),
                            lng(k, "zähler"), lng(k, "erstellt_ms"), lng(k, "zuletzt_ms"), str(k, "aaguid"),
                            List.copyOf(ways)));
                }
            }
        } catch (Json.JsonException | ClassCastException | NullPointerException e) {
            // Kaputte Datei: Start abbrechen statt mit leerer Liste weiterzumachen – sonst wäre „nur Schlüssel“
            // still aus und das Passwort wieder gültig (fail-closed).
            throw new IOException("fido.json unlesbar: " + e.getMessage(), e);
        }
    }

    private static String str(Json.Obj o, String k) {
        return ((Json.Str) o.get(k)).value();
    }

    private static long lng(Json.Obj o, String k) {
        return ((Json.Num) o.get(k)).exactLong().orElseThrow();
    }

    private void save() throws IOException {
        List<Object> list = new ArrayList<>();
        for (Key k : keys) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", k.id());
            m.put("name", k.name());
            m.put("alg", k.alg());
            m.put("schlüssel", k.key());
            m.put("zähler", k.counter());
            m.put("erstellt_ms", k.created());
            m.put("zuletzt_ms", k.lastUsed());
            m.put("aaguid", k.aaguid());
            m.put("wege", k.transports());
            list.add(m);
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("benutzer", userId);
        root.put("nur_schlüssel", keyOnly);
        root.put("schlüssel", list);
        Path tmp = file.resolveSibling(file.getFileName() + ".neu");
        Files.writeString(tmp, Json.write(root) + "\n", StandardCharsets.UTF_8);
        try {
            Files.setPosixFilePermissions(tmp, PosixFilePermissions.fromString("rw-------"));
        } catch (UnsupportedOperationException e) {
            LOG.fine("dashboard | keine_posix_rechte"); // Windows (Tests)
        }
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }
}
