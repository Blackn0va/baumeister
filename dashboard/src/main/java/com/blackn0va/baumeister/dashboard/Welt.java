package com.blackn0va.baumeister.dashboard;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Weltsteuerung (2026-12-08): Tageszeit, Wetter und Spielregeln aus dem Dashboard, ohne Befehle tippen.
 *
 * Gemessen auf dev01 (Paper 26.2): Spielregeln heißen jetzt snake_case (keep_inventory statt keepInventory, advance_time
 * statt doDaylightCycle, do_fire_tick gibt es nicht mehr), und Essentials überschreibt /time und /weather mit anderer
 * Syntax. Deshalb: die Vanilla-Befehle minecraft:time / minecraft:weather, und von der festen Regelliste zeigt die Seite
 * nur, was der Server mit „is currently set to“ bestätigt – unbekannte Namen fallen still weg, auch nach einem Update.
 *
 * Jeder Befehl ist fest zusammengesetzt; aus der Anfrage kommen nur ein Schlüssel aus der Liste und ein geprüfter Wert.
 *
 * Threads: zustandslos. Fehler: Dashboard.UserError.
 */
final class Welt {

    /** typ: bool oder int (min..max); Bezeichnung für die Seite. */
    record Regel(String name, String typ, int min, int max, String text) {
    }

    static final List<Regel> REGELN = List.of(
            new Regel("keep_inventory", "bool", 0, 0, "Inventar nach dem Tod behalten"),
            new Regel("advance_time", "bool", 0, 0, "Tag-Nacht-Wechsel"),
            new Regel("advance_weather", "bool", 0, 0, "Wetterwechsel"),
            new Regel("mob_griefing", "bool", 0, 0, "Monster verändern Blöcke (Creeper, Endermen)"),
            new Regel("spawn_mobs", "bool", 0, 0, "Monster und Tiere erscheinen"),
            new Regel("spawn_phantoms", "bool", 0, 0, "Phantome bei Schlafmangel"),
            new Regel("pvp", "bool", 0, 0, "Spieler können einander schaden"),
            new Regel("natural_health_regeneration", "bool", 0, 0, "Leben erholt sich von selbst"),
            new Regel("immediate_respawn", "bool", 0, 0, "Sofort wiederbeleben (ohne Todesbildschirm)"),
            new Regel("fall_damage", "bool", 0, 0, "Fallschaden"),
            new Regel("fire_damage", "bool", 0, 0, "Feuerschaden"),
            new Regel("drowning_damage", "bool", 0, 0, "Ertrinken"),
            new Regel("freeze_damage", "bool", 0, 0, "Erfrieren"),
            new Regel("show_death_messages", "bool", 0, 0, "Todesmeldungen im Chat"),
            new Regel("show_advancement_messages", "bool", 0, 0, "Fortschritte im Chat"),
            new Regel("raids", "bool", 0, 0, "Überfälle"),
            new Regel("spawn_patrols", "bool", 0, 0, "Plünderer-Patrouillen"),
            new Regel("spawn_wandering_traders", "bool", 0, 0, "Fahrende Händler"),
            new Regel("locator_bar", "bool", 0, 0, "Ortungsleiste"),
            new Regel("players_sleeping_percentage", "int", 0, 100, "Anteil Schlafender für die Nacht (%)"),
            new Regel("random_tick_speed", "int", 0, 100, "Wachstumsgeschwindigkeit (random tick)"),
            new Regel("fire_spread_radius_around_player", "int", 0, 512, "Feuer breitet sich nur so nah am Spieler aus"),
            new Regel("max_entity_cramming", "int", 0, 200, "Höchstzahl Wesen auf einem Fleck"),
            new Regel("respawn_radius", "int", 0, 64, "Streuung des Wiedereinstiegs um den Spawn"));

    static final Map<String, String> ZEITEN = Map.of("morgen", "day", "mittag", "noon", "abend", "night",
            "mitternacht", "midnight");
    static final Map<String, String> WETTER = Map.of("klar", "clear", "regen", "rain", "gewitter", "thunder");
    private static final Pattern VALUE = Pattern.compile("is currently set to: ?(\\S+)");
    private static final Logger LOG = Logger.getLogger("dashboard");

    private final BaumeisterLink.Console console;

    Welt(BaumeisterLink.Console console) {
        this.console = console;
    }

    /** Alle Regeln der Liste, die der Server kennt, mit aktuellem Wert. */
    List<Map<String, Object>> rules() throws Dashboard.UserError {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Regel r : REGELN) {
            String answer = console.run("gamerule " + r.name());
            Matcher m = VALUE.matcher(answer);
            if (!m.find()) {
                continue; // diese Fassung kennt die Regel nicht
            }
            Map<String, Object> e = new LinkedHashMap<>();
            e.put("name", r.name());
            e.put("text", r.text());
            e.put("typ", r.typ());
            e.put("wert", m.group(1));
            if (r.typ().equals("int")) {
                e.put("min", r.min());
                e.put("max", r.max());
            }
            out.add(e);
        }
        return out;
    }

    String setRule(String name, String value, String by) throws Dashboard.UserError {
        Regel r = REGELN.stream().filter(x -> x.name().equals(name)).findFirst()
                .orElseThrow(() -> new Dashboard.UserError(400, "Diese Spielregel ist nicht freigegeben."));
        String v = value == null ? "" : value.strip();
        if (r.typ().equals("bool")) {
            if (!v.equals("true") && !v.equals("false")) {
                throw new Dashboard.UserError(400, "true oder false.");
            }
        } else {
            int n;
            try {
                n = Integer.parseInt(v);
            } catch (NumberFormatException e) {
                throw new Dashboard.UserError(400, "Ganze Zahl erwartet.");
            }
            if (n < r.min() || n > r.max()) {
                throw new Dashboard.UserError(400, r.min() + " bis " + r.max() + ".");
            }
            v = Integer.toString(n);
        }
        LOG.info("dashboard | spielregel | von=" + by + " regel=" + r.name() + " wert=" + v);
        return console.run("gamerule " + r.name() + " " + v);
    }

    String time(String what, String by) throws Dashboard.UserError {
        String t = ZEITEN.get(what == null ? "" : what);
        if (t == null) {
            throw new Dashboard.UserError(400, "Zeit: morgen, mittag, abend oder mitternacht.");
        }
        LOG.info("dashboard | zeit | von=" + by + " auf=" + what);
        return console.run("minecraft:time set " + t);
    }

    String weather(String what, String by) throws Dashboard.UserError {
        String w = WETTER.get(what == null ? "" : what);
        if (w == null) {
            throw new Dashboard.UserError(400, "Wetter: klar, regen oder gewitter.");
        }
        LOG.info("dashboard | wetter | von=" + by + " auf=" + what);
        return console.run("minecraft:weather " + w);
    }
}
