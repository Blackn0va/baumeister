package com.blackn0va.baumeister.dashboard;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Kleinster CBOR-Leser (RFC 8949) für WebAuthn (2026-12-08): attestationObject und COSE-Schlüssel.
 *
 * Warum selbst: Das Dashboard hat bewusst keine Bibliothek (nur JDK). WebAuthn braucht nur einen kleinen Teil von
 * CBOR – ganze Zahlen, Byte- und Textketten, Felder, Tabellen, true/false/null, alles mit bestimmter Länge. Was der
 * Leser nicht kennt (Kommazahlen, Tags, unbestimmte Längen), lehnt er ab, statt zu raten (fail-closed).
 * {@link #position()} sagt, wo ein Wert endete: In authData folgt auf den COSE-Schlüssel ohne Längenangabe ggf. noch
 * ein Erweiterungsblock.
 *
 * Grenzen gegen präparierte Eingaben: Tiefe 8, je Feld/Tabelle höchstens 1024 Einträge, Längen nie über das Ende der
 * Eingabe hinaus.
 *
 * Threads: ein Objekt je Lesevorgang. Fehler: IllegalArgumentException mit deutschem Text.
 */
final class Cbor {

    private static final int MAX_DEPTH = 8;
    private static final int MAX_ITEMS = 1024;

    private final byte[] in;
    private int pos;

    Cbor(byte[] in, int start) {
        this.in = in;
        this.pos = start;
    }

    static Object decode(byte[] in) {
        Cbor c = new Cbor(in, 0);
        Object v = c.next();
        if (c.pos != in.length) {
            throw new IllegalArgumentException("CBOR: Daten hinter dem Wert.");
        }
        return v;
    }

    int position() {
        return pos;
    }

    Object next() {
        return read(0);
    }

    private Object read(int depth) {
        if (depth > MAX_DEPTH) {
            throw new IllegalArgumentException("CBOR: zu tief verschachtelt.");
        }
        int first = u8();
        int major = first >>> 5;
        int info = first & 0x1f;
        if (major == 7) {
            return switch (info) {
                case 20 -> Boolean.FALSE;
                case 21 -> Boolean.TRUE;
                case 22 -> null;
                default -> throw new IllegalArgumentException("CBOR: einfacher Wert " + info + " nicht unterstützt.");
            };
        }
        long arg = argument(info);
        return switch (major) {
            case 0 -> arg;
            case 1 -> -1 - arg;
            case 2 -> bytes(arg);
            case 3 -> new String(bytes(arg), StandardCharsets.UTF_8);
            case 4 -> {
                List<Object> l = new ArrayList<>();
                for (long i = 0; i < count(arg); i++) {
                    l.add(read(depth + 1));
                }
                yield l;
            }
            case 5 -> {
                Map<Object, Object> m = new LinkedHashMap<>();
                for (long i = 0; i < count(arg); i++) {
                    Object k = read(depth + 1);
                    if (!(k instanceof Long) && !(k instanceof String)) {
                        throw new IllegalArgumentException("CBOR: Schlüssel muss Zahl oder Text sein.");
                    }
                    if (m.put(k, read(depth + 1)) != null) {
                        throw new IllegalArgumentException("CBOR: doppelter Schlüssel.");
                    }
                }
                yield m;
            }
            default -> throw new IllegalArgumentException("CBOR: Typ " + major + " (Tag) nicht unterstützt.");
        };
    }

    private long argument(int info) {
        if (info < 24) {
            return info;
        }
        int n = switch (info) {
            case 24 -> 1;
            case 25 -> 2;
            case 26 -> 4;
            case 27 -> 8;
            default -> throw new IllegalArgumentException("CBOR: unbestimmte Länge nicht unterstützt.");
        };
        long v = 0;
        for (int i = 0; i < n; i++) {
            v = (v << 8) | u8();
        }
        if (v < 0) {
            throw new IllegalArgumentException("CBOR: Zahl zu groß.");
        }
        return v;
    }

    private static long count(long n) {
        if (n > MAX_ITEMS) {
            throw new IllegalArgumentException("CBOR: zu viele Einträge.");
        }
        return n;
    }

    private byte[] bytes(long n) {
        if (n > in.length - pos) {
            throw new IllegalArgumentException("CBOR: Länge über das Ende hinaus.");
        }
        byte[] b = java.util.Arrays.copyOfRange(in, pos, pos + (int) n);
        pos += (int) n;
        return b;
    }

    private int u8() {
        if (pos >= in.length) {
            throw new IllegalArgumentException("CBOR: Daten zu kurz.");
        }
        return in[pos++] & 0xff;
    }
}
