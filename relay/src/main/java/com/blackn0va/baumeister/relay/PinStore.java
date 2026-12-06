package com.blackn0va.baumeister.relay;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Die erlaubten App-Pins, wie sie gerade in der Konfiguration stehen.
 *
 * Neu geladen wird im Betrieb: Der Takt sieht alle 2 s nach Änderungszeit und Größe der Datei, und jeder Handshake
 * tut es auch. Ein entfernter Pin gilt damit für die nächste Verbindung sofort, und die laufende Sitzung dieses Pins
 * schließt der Takt mit 1008 „pin_entzogen“ – ohne Neustart (docs/kanal-v1.md, Abschnitt 1).
 *
 * Fail-closed beim Neuladen: Ist die geänderte Datei ungültig (Tippfehler, halb gespeichert), gilt KEIN Pin mehr, bis
 * sie wieder stimmt. Vorher-Stand behalten hieße: Wer einen Pin entfernt und sich dabei vertippt, entzieht nichts.
 * Andere Werte (Ports, Schlüssel) wirken erst nach einem Neustart; das Log sagt es.
 *
 * Rechenknoten (Vertrag v014): knoten.* aus der Konfiguration und aus knoten.datei (vom Plugin gepflegt) gelten als
 * Klasse „knoten“. Ist die Knotendatei ungültig, gilt KEIN Pin aus ihr – erlaubt.* und knoten.* der Hauptdatei bleiben.
 * Steht ein Pin oder Name der Knotendatei schon in der Hauptdatei, gewinnt die Hauptdatei (Log-Zeile): Das Plugin darf
 * eine eigene App nie zum Knoten herabstufen und keinen Knoten unter dem Namen einer eigenen App eintragen.
 *
 * Threads: nameFor()/peerFor() lock-frei (volatile Karte); refresh() synchronisiert. Fehler: werden geloggt, nie
 * geworfen.
 */
final class PinStore {

    /** Wer zu einem Pin gehört; node = Rechenknoten (nur freigegebene Anfragen). */
    record Peer(String name, boolean node) {
    }

    private static final Logger LOG = RelayLog.LOG;

    private final Path file;
    private final Supplier<Map<String, String>> env;
    private final RelayConfig started;
    private volatile Map<String, Peer> byPin;
    private Object stamp;
    private Object nodeStamp;
    private Path nodeFile;
    /** Stand der Hauptdatei (nach dem letzten gelungenen Lesen); null = ungültig, dann gilt gar nichts. */
    private RelayConfig current;

    /** Aus einer geladenen Konfiguration; file null = feste Pins (Tests ohne Datei). */
    PinStore(RelayConfig config, Supplier<Map<String, String>> env) {
        this.file = config.file();
        this.env = env;
        this.started = config;
        this.current = config;
        this.nodeFile = config.nodeFile();
        this.byPin = merge(config, Map.of());
        // Kein Stempel: Der erste refresh (nach 2 s) liest die Datei sicher noch einmal (zweite Sicherheitsprüfung
        // 2026-11-08, N4). Vorher galt der Stempel von NACH dem Entschlüsseln des Schlüssels – wer die Datei in
        // diesem Fenster änderte (Pin entzogen), dessen Änderung galt erst bei der nächsten Änderung.
        this.stamp = null;
        this.nodeStamp = null;
    }

    /** Feste Pins ohne Datei (Tests). */
    PinStore(Map<String, String> pinsByName) {
        this(pinsByName, Map.of());
    }

    /** Feste Pins und Knoten ohne Datei (Tests). */
    PinStore(Map<String, String> pinsByName, Map<String, String> nodesByName) {
        this.file = null;
        this.env = Map::of;
        this.started = null;
        this.byPin = invert(pinsByName, nodesByName);
        this.stamp = null;
    }

    /** Name zum Pin oder null. */
    String nameFor(String pin) {
        Peer p = byPin.get(pin);
        return p == null ? null : p.name();
    }

    /** Eintrag zum Pin oder null. */
    Peer peerFor(String pin) {
        return byPin.get(pin);
    }

    int size() {
        return byPin.size();
    }

    /** Pins direkt ersetzen (Tests). */
    void replace(Map<String, String> pinsByName) {
        byPin = invert(pinsByName, Map.of());
    }

    /** Pins und Knoten direkt ersetzen (Tests). */
    void replace(Map<String, String> pinsByName, Map<String, String> nodesByName) {
        byPin = invert(pinsByName, nodesByName);
    }

    /** Neu laden, falls sich eine der Dateien geändert hat. true: Die Pins wurden neu gesetzt. */
    synchronized boolean refresh() {
        if (file == null) {
            return false;
        }
        Object now = stamp(file);
        Object nodesNow = stamp(nodeFile);
        if (now.equals(stamp) && nodesNow.equals(nodeStamp)) {
            return false;
        }
        boolean mainChanged = !now.equals(stamp);
        stamp = now;
        if (mainChanged) {
            try {
                current = RelayConfig.load(file, env.get());
                nodeFile = current.nodeFile();
                nodesNow = stamp(nodeFile);
            } catch (ConfigException e) {
                current = null;
                byPin = Map.of();
                nodeStamp = null;
                LOG.log(Level.SEVERE, "relay | konfig_ungültig | alle_apps_gesperrt=ja grund=" + e.getMessage());
                return true;
            }
        }
        if (current == null) {
            return mainChanged;
        }
        nodeStamp = nodesNow;
        Map<String, String> fileNodes = Map.of();
        if (nodeFile != null) {
            try {
                fileNodes = RelayConfig.readNodeFile(nodeFile);
            } catch (ConfigException e) {
                LOG.log(Level.SEVERE, "relay | knotendatei_ungültig | knoten_aus_datei_gesperrt=ja grund="
                        + e.getMessage());
            }
        }
        RelayConfig c = current;
        byPin = merge(c, fileNodes);
        if (mainChanged) {
            LOG.info(() -> "relay | pins_neu_geladen | anzahl=" + c.pins().size() + " apps=" + summary(c.pins())
                    + " knoten=" + summary(nodesOf(byPin)));
            if (started != null && (!c.local().equals(started.local()) || !c.external().equals(started.external())
                    || !c.keystore().equals(started.keystore()) || !c.password().equals(started.password())
                    || !c.status().equals(started.status()))) {
                LOG.warning("relay | konfig_geändert | wirkt_erst_nach=neustart (nur erlaubt.*/knoten.* gilt sofort)");
            }
        } else {
            LOG.info(() -> "relay | knoten_neu_geladen | knoten=" + summary(nodesOf(byPin)));
        }
        return true;
    }

    /** Hauptdatei plus Knotendatei; Kollisionen mit der Hauptdatei verwirft die Knotendatei (Log-Zeile). */
    private static Map<String, Peer> merge(RelayConfig c, Map<String, String> fileNodes) {
        Map<String, String> nodes = new java.util.LinkedHashMap<>(c.nodes());
        java.util.Set<String> mainPins = new java.util.HashSet<>(c.pins().values());
        mainPins.addAll(c.nodes().values());
        fileNodes.forEach((name, pin) -> {
            if (c.pins().containsKey(name) || c.nodes().containsKey(name) || mainPins.contains(pin)) {
                LOG.warning("relay | knoten_verworfen | name=" + name + " pin=" + Pins.brief(pin)
                        + " grund=steht_schon_in_der_hauptdatei");
                return;
            }
            nodes.put(name, pin);
        });
        return invert(c.pins(), nodes);
    }

    private static Map<String, String> nodesOf(Map<String, Peer> byPin) {
        Map<String, String> m = new java.util.TreeMap<>();
        byPin.forEach((pin, p) -> {
            if (p.node()) {
                m.put(p.name(), pin);
            }
        });
        return m;
    }

    /** Name=Kurzpin, fürs Log. */
    static String summary(Map<String, String> pinsByName) {
        StringBuilder b = new StringBuilder();
        pinsByName.forEach((name, pin) -> b.append(b.isEmpty() ? "" : ",").append(name).append('=')
                .append(Pins.brief(pin)));
        return b.isEmpty() ? "-" : b.toString();
    }

    private static Map<String, Peer> invert(Map<String, String> pinsByName, Map<String, String> nodesByName) {
        Map<String, Peer> m = new HashMap<>();
        nodesByName.forEach((name, pin) -> m.put(pin, new Peer(name, true)));
        // Eigene Apps zuletzt: Ein Pin in beiden Klassen ist damit „erlaubt“ (fail-safe in Richtung des Betreibers).
        pinsByName.forEach((name, pin) -> m.put(pin, new Peer(name, false)));
        return Map.copyOf(m);
    }

    /** Änderungszeit und Größe; fehlt die Datei, ein eigener Wert – der Wechsel löst ein Neuladen (und Sperren) aus. */
    private static Object stamp(Path file) {
        if (file == null) {
            return "";
        }
        try {
            BasicFileAttributes a = Files.readAttributes(file, BasicFileAttributes.class);
            // Volle Auflösung (ext4: ns) statt toMillis(): zwei Änderungen in derselben Millisekunde zählen beide.
            return a.lastModifiedTime() + ":" + a.size() + ":" + a.fileKey();
        } catch (IOException e) {
            return "fehlt:" + e.getClass().getSimpleName();
        }
    }
}
