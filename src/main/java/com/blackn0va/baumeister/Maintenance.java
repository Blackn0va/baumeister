package com.blackn0va.baumeister;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

import java.util.Collection;
import java.util.Collections;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Wartungsmodus (2026-12-16), der Teil ohne Bukkit: Zustand, wer hinein darf, die Texte und das Format der Datei.
 *
 * Wozu: Für ein Update, eine Wiederherstellung oder einen Umbau an der Welt soll der Server laufen, aber ohne
 * Spieler. Bisher blieb dafür nur die Whitelist (verstellt die Liste, die sonst gilt, und sagt niemandem, warum er
 * nicht hineinkommt) oder Stoppen. Jetzt: /bm wartung an [Grund] trennt alle ohne Zugang, weist neue Verbindungen mit
 * dem Grund ab, zeigt ihn in der Serverliste – und übersteht einen Neustart, denn gerade der gehört meist zur Wartung.
 *
 * Wer hinein darf: Operatoren und die Namen auf der Liste. Nicht nach Recht (baumeister.admin): Abgewiesen wird in
 * AsyncPlayerPreLoginEvent, also bevor es einen Spieler gibt, den man nach Rechten fragen könnte – und auf dev01 kommen
 * die Rechte aus LuckPerms, ops.json ist dort leer. Deshalb nimmt das Einschalten jeden Admin, der gerade online ist,
 * und den Absender selbst in die Liste auf; wer fehlt, kommt mit „erlauben“ dazu. PlayerLoginEvent (dort gäbe es die
 * Rechte) ist bewusst nicht benutzt: Paper führt es als abgekündigt und schaltet nach seiner Doku für jedes Plugin,
 * das darauf hört, in ein älteres Anmeldeverhalten zurück – hier nicht nachgemessen (kein Paper-Server zur Hand), aber
 * Grund genug, auf einem Server mit Paper 26.2 keine neue Abhängigkeit davon zu schaffen.
 *
 * Ausgesperrt bleibt niemand: Konsole und RCON (Server-Dashboard) können immer ausschalten.
 *
 * Datei wartung.json unlesbar oder unsinnig = Wartung AN (fail-closed, {@link #unreadable}): Wer für eine heikle
 * Wartung zugemacht hat, soll nach dem Neustart nicht wegen eines Tippfehlers in der Datei Spieler in der halb
 * umgebauten Welt haben. Der umgekehrte Irrtum fällt sofort auf (Serverliste, Dashboard) und ist mit einem Befehl weg.
 *
 * Threads: unveränderliche Werte, beliebig. Fehler: IllegalArgumentException für eine kaputte Datei.
 */
final class Maintenance {

    static final int MAX_REASON = 80;
    static final int MAX_ALLOWED = 50;
    static final int MAX_FILE = 16 * 1024;
    static final String DEFAULT_REASON = "Wartungsarbeiten";
    /** Spielernamen wie im Dashboard (Dashboard.PLAYER): Java-Namen, mit „.“ davor die Bedrock-Namen von Geyser. */
    static final Pattern NAME = Pattern.compile("\\.?[A-Za-z0-9_]{1,16}");

    private Maintenance() {
    }

    /** Zustand der Wartung. {@code allowed}: Namen in Kleinbuchstaben, sortiert, nicht veränderbar. */
    record State(boolean on, String reason, long sinceMs, String by, Set<String> allowed) {

        static final State OFF = new State(false, "", 0, "", Set.of());

        State {
            reason = reason == null ? "" : reason;
            by = by == null ? "" : by;
            allowed = Collections.unmodifiableSet(new TreeSet<>(allowed));
        }
    }

    // ---------------------------------------------------------------- Übergänge

    /** Grund aus einer Eingabe: ohne Farbcodes und Steuerzeichen, gekürzt; leer = {@link #DEFAULT_REASON}. */
    static String cleanReason(String raw) {
        String r = Texts.clean(raw, MAX_REASON);
        return r.isEmpty() ? DEFAULT_REASON : r;
    }

    /**
     * Einschalten. Läuft die Wartung schon, ändert sich nur der Grund – „seit“ bleibt, sonst sähe eine lange Wartung
     * nach jedem neuen Grund frisch aus. {@code stay}: wer beim Einschalten bleiben darf und deshalb auf die Liste
     * kommt (Absender, Admins online); über {@link #MAX_ALLOWED} hinaus kommt niemand dazu.
     */
    static State on(State s, String reason, long now, String by, Collection<String> stay) {
        Set<String> allowed = new TreeSet<>(s.allowed());
        for (String name : stay) {
            if (allowed.size() < MAX_ALLOWED && NAME.matcher(name).matches()) {
                allowed.add(name.toLowerCase(Locale.ROOT));
            }
        }
        return new State(true, cleanReason(reason), s.on() ? s.sinceMs() : now, Texts.clean(by, 40), allowed);
    }

    /** Ausschalten; die Liste bleibt für das nächste Mal. */
    static State off(State s) {
        return new State(false, "", 0, "", s.allowed());
    }

    /** Namen erlauben; null, wenn der Name ungültig oder die Liste voll ist. */
    static State allow(State s, String name) {
        if (name == null || !NAME.matcher(name).matches()) {
            return null;
        }
        Set<String> allowed = new TreeSet<>(s.allowed());
        if (!allowed.add(name.toLowerCase(Locale.ROOT))) {
            return s;
        }
        return allowed.size() > MAX_ALLOWED ? null : new State(s.on(), s.reason(), s.sinceMs(), s.by(), allowed);
    }

    /** Namen von der Liste nehmen (unbekannt = unverändert). */
    static State deny(State s, String name) {
        Set<String> allowed = new TreeSet<>(s.allowed());
        allowed.remove(name == null ? "" : name.toLowerCase(Locale.ROOT));
        return new State(s.on(), s.reason(), s.sinceMs(), s.by(), allowed);
    }

    // ---------------------------------------------------------------- Entscheidung und Texte

    /** Darf dieser Spieler jetzt auf den Server? Ohne Wartung jeder; sonst Operatoren und die Liste. */
    static boolean mayEnter(State s, String name, UUID id, Set<UUID> operators) {
        return !s.on() || id != null && operators.contains(id)
                || name != null && s.allowed().contains(name.toLowerCase(Locale.ROOT));
    }

    /** Was ein abgewiesener oder getrennter Spieler liest. */
    static String kickText(State s) {
        return "§6Der Server wird gerade gewartet.\n§7" + (s.reason().equals(DEFAULT_REASON) ? ""
                : "Grund: " + s.reason() + "\n§7") + "Bitte später noch einmal versuchen.";
    }

    /** Zeilen für die Serverliste während der Wartung. */
    static String motd(State s) {
        return "§6Wartungsmodus\n§7" + s.reason();
    }

    /** Dauer in Worten: „unter 1 min“, „12 min“, „3 h 5 min“, „2 Tage 3 h“. */
    static String duration(long ms) {
        long min = Math.max(0, ms) / 60_000;
        if (min < 1) {
            return "unter 1 min";
        }
        if (min < 60) {
            return min + " min";
        }
        long h = min / 60;
        if (h < 48) {
            return h + " h" + (min % 60 > 0 ? " " + min % 60 + " min" : "");
        }
        return h / 24 + " Tage" + (h % 24 > 0 ? " " + h % 24 + " h" : "");
    }

    /** Statuszeile für /bm wartung. */
    static String describe(State s, long now, int rejected) {
        String list = s.allowed().isEmpty() ? "nur Operatoren" : "Operatoren und " + String.join(", ", s.allowed());
        if (!s.on()) {
            return "Wartungsmodus aus. Bei einer Wartung dürfen hinein: " + list + ".";
        }
        return "Wartungsmodus an seit " + duration(now - s.sinceMs()) + " (" + s.reason() + ", von " + s.by()
                + "). Hinein dürfen: " + list + ". Abgewiesen: " + rejected + ".";
    }

    // ---------------------------------------------------------------- Datei

    /** Zustand nach einer unlesbaren Datei: zu, nur Operatoren (siehe Kopf). */
    static State unreadable(long now) {
        return new State(true, "Zustand der Wartung unlesbar – /bm wartung aus hebt sie auf", now, "Baumeister",
                Set.of());
    }

    static String toJson(State s) {
        JsonObject o = new JsonObject();
        o.addProperty("v", 1);
        o.addProperty("an", s.on());
        o.addProperty("grund", s.reason());
        o.addProperty("seit_ms", s.sinceMs());
        o.addProperty("von", s.by());
        JsonArray a = new JsonArray();
        s.allowed().forEach(a::add);
        o.add("erlaubt", a);
        return o.toString();
    }

    /**
     * Streng gelesen: Fehlt „an“, hat ein Feld den falschen Typ oder steht ein unmöglicher Name in der Liste, gilt die
     * ganze Datei als kaputt – ein halb verstandener Zustand wäre geraten.
     */
    static State parse(String text) {
        try {
            JsonElement root = JsonParser.parseString(text);
            if (!root.isJsonObject()) {
                throw new IllegalArgumentException("kein JSON-Objekt");
            }
            JsonObject o = root.getAsJsonObject();
            boolean on = bool(o, "an");
            long since = o.has("seit_ms") ? o.getAsJsonPrimitive("seit_ms").getAsLong() : 0;
            if (since < 0) {
                throw new IllegalArgumentException("seit_ms negativ");
            }
            Set<String> allowed = new TreeSet<>();
            if (o.has("erlaubt")) {
                for (JsonElement e : o.getAsJsonArray("erlaubt")) {
                    String name = e.getAsJsonPrimitive().getAsString();
                    if (!NAME.matcher(name).matches()) {
                        throw new IllegalArgumentException("ungültiger Name in erlaubt");
                    }
                    allowed.add(name.toLowerCase(Locale.ROOT));
                }
            }
            if (allowed.size() > MAX_ALLOWED) {
                throw new IllegalArgumentException("mehr als " + MAX_ALLOWED + " Namen");
            }
            return new State(on, on ? cleanReason(text(o, "grund")) : "", on ? since : 0,
                    on ? Texts.clean(text(o, "von"), 40) : "", allowed);
        } catch (JsonParseException | IllegalStateException | ClassCastException | NumberFormatException e) {
            // Gson meldet falsche Typen je nach Stelle mit einer dieser vier – alle heißen „Datei kaputt“.
            throw new IllegalArgumentException("wartung.json unlesbar: " + e.getMessage(), e);
        }
    }

    private static boolean bool(JsonObject o, String key) {
        if (!o.has(key) || !o.get(key).isJsonPrimitive() || !o.getAsJsonPrimitive(key).isBoolean()) {
            throw new IllegalArgumentException(key + " fehlt oder ist kein Wahrheitswert");
        }
        return o.getAsJsonPrimitive(key).getAsBoolean();
    }

    private static String text(JsonObject o, String key) {
        return o.has(key) ? o.getAsJsonPrimitive(key).getAsString() : "";
    }
}
