package com.blackn0va.baumeister;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;

import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.event.server.ServerListPingEvent;

/**
 * Wartungsmodus am Server (2026-12-16): /bm wartung, das Abweisen neuer Verbindungen, die Zeile in der Serverliste,
 * die Datei und der Stand für das Server-Dashboard. Regeln und Texte stehen in {@link Maintenance}.
 *
 * Threads: Abgewiesen wird in AsyncPlayerPreLoginEvent, die Serverliste fragt aus Netty-Threads – beide laufen NICHT
 * im Hauptthread und fassen deshalb kein Bukkit an. Sie lesen nur {@link #state} und {@link #ops}, zwei volatile
 * Verweise auf unveränderliche Werte, die der Hauptthread austauscht (Befehl, {@link #tick} alle 5 s). Deshalb
 * wirkt ein frisch vergebenes /op während einer Wartung erst nach bis zu 5 s.
 * Geschrieben wird wartung.json im Hintergrund ({@link Host#async}), gelesen einmal beim Start in onEnable
 * (höchstens 16 KiB). Jeder Schreiber nimmt den Zustand von JETZT, nicht den beim Auftrag, und
 * sie schreiben nacheinander: Zwei Befehle kurz hintereinander landen sonst in beliebiger Reihenfolge auf der Platte.
 * {@link #shutdown} schreibt beim Stoppen selbst, falls der Hintergrund noch nicht dran war – „wartung an“ und gleich
 * danach „stop“ ist der übliche Ablauf, und ohne das wäre der Server nach dem Neustart wieder offen.
 *
 * Fehler: Schreibfehler nur ins Log – der Zustand im Speicher gilt weiter, überlebt dann aber keinen Neustart; der
 * Absender bekommt das gesagt, sobald der Fehler bekannt ist (beim nächsten Befehl).
 */
final class MaintenanceService implements Listener {

    static final String FILE = "wartung.json";
    private static final Logger LOG = Logger.getLogger("Baumeister");
    private static final List<String> VERBS = List.of("an", "aus", "status", "erlauben", "verbieten");

    /** Was der Dienst vom Server braucht – als Schnittstelle, damit der Test ohne Server auskommt. */
    interface Host {
        /** Spieler online. Hauptthread. */
        Collection<? extends Player> players();

        /** Kennungen der Operatoren. Hauptthread. */
        Set<UUID> operators();

        /** Im Hintergrund ausführen (Dateizugriff). */
        void async(Runnable r);

        long now();
    }

    private final Host host;
    private final Path file;
    private volatile Maintenance.State state = Maintenance.State.OFF;
    private volatile Set<UUID> ops = Set.of();
    private final AtomicInteger rejected = new AtomicInteger();
    private volatile String writeError;
    /** Zustand geändert, aber noch nicht auf der Platte. */
    private volatile boolean dirty;
    private final Object writeLock = new Object();

    MaintenanceService(Host host, Path file) {
        this.host = host;
        this.file = file;
    }

    static List<String> verbs() {
        return VERBS;
    }

    Maintenance.State state() {
        return state;
    }

    /** Einmal beim Start, im Hauptthread: ohne Datei aus, mit kaputter Datei zu (Maintenance.unreadable). */
    void load() {
        ops = Set.copyOf(host.operators());
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            byte[] raw = in.readNBytes(Maintenance.MAX_FILE + 1);
            if (raw.length > Maintenance.MAX_FILE) {
                throw new IllegalArgumentException("wartung.json ist größer als " + Maintenance.MAX_FILE + " Byte");
            }
            state = Maintenance.parse(new String(raw, StandardCharsets.UTF_8));
        } catch (IOException | IllegalArgumentException e) {
            state = Maintenance.unreadable(host.now());
            LOG.warning("wartung | datei_unlesbar | grund=" + e.getMessage() + " folge=wartung_an");
        }
        Maintenance.State s = state;
        if (s.on()) {
            LOG.warning("wartung | läuft_weiter | grund=" + s.reason() + " seit=" + Maintenance.duration(
                    host.now() - s.sinceMs()) + " erlaubt=" + s.allowed().size());
        }
    }

    /**
     * Hauptthread, alle 5 s; ohne Wartung nichts. Legt die Operatoren für die Entscheidung im Anmelde-Thread bereit
     * und trennt, wer online ist, obwohl er nicht hinein dürfte: Wer sich verbindet, während der Server noch startet
     * (der Port ist offen, bevor die Plugins geladen sind), kommt an onPreLogin vorbei, ebenso wer während der Wartung
     * sein Op verliert.
     */
    void tick() {
        Maintenance.State s = state;
        if (!s.on()) {
            return;
        }
        Set<UUID> operators = Set.copyOf(host.operators());
        ops = operators;
        for (Player p : List.copyOf(host.players())) {
            if (!Maintenance.mayEnter(s, p.getName(), p.getUniqueId(), operators)) {
                LOG.info("wartung | nachträglich_getrennt | name=" + p.getName());
                p.kickPlayer(Maintenance.kickText(s));
            }
        }
    }

    // ---------------------------------------------------------------- Ereignisse (nicht im Hauptthread)

    /**
     * HIGH: nach den Plugins, die eine Verbindung aus eigenen Gründen ablehnen (ihr Text bleibt), vor MONITOR.
     * Wer schon abgelehnt ist, bleibt es mit seinem Grund.
     */
    @EventHandler(priority = EventPriority.HIGH)
    public void onPreLogin(AsyncPlayerPreLoginEvent event) {
        Maintenance.State s = state;
        if (event.getLoginResult() != AsyncPlayerPreLoginEvent.Result.ALLOWED
                || Maintenance.mayEnter(s, event.getName(), event.getUniqueId(), ops)) {
            return;
        }
        rejected.incrementAndGet();
        event.disallow(AsyncPlayerPreLoginEvent.Result.KICK_OTHER, Maintenance.kickText(s));
    }

    @EventHandler
    public void onPing(ServerListPingEvent event) {
        Maintenance.State s = state;
        if (s.on()) {
            event.setMotd(Maintenance.motd(s));
        }
    }

    // ---------------------------------------------------------------- Befehl (Hauptthread)

    /** /bm wartung [status] | an [Grund] | aus | erlauben &lt;Name&gt; | verbieten &lt;Name&gt;. Recht prüft der Aufrufer. */
    void command(CommandSender sender, String label, String[] args) {
        String verb = args.length < 2 ? "status" : args[1].toLowerCase(Locale.ROOT);
        switch (verb) {
            case "status" -> Texts.info(sender, Maintenance.describe(state, host.now(), rejected.get()));
            case "an", "ein" -> turnOn(sender, String.join(" ", List.of(args).subList(2, args.length)));
            case "aus" -> turnOff(sender);
            case "erlauben", "verbieten" -> {
                if (args.length != 3 || !Maintenance.NAME.matcher(args[2]).matches()) {
                    Texts.info(sender, "So: /" + label + " wartung " + verb + " <Spielername>");
                    return;
                }
                list(sender, verb.equals("erlauben"), args[2]);
            }
            default -> Texts.info(sender, "/" + label + " wartung [status] · an [Grund] · aus · erlauben <Name> · "
                    + "verbieten <Name> – Server für Spieler schließen, ohne ihn zu stoppen");
        }
        String err = writeError;
        if (err != null) {
            Texts.info(sender, "Achtung: wartung.json ließ sich nicht schreiben (" + err + ") – der Zustand gilt nur "
                    + "bis zum nächsten Neustart.");
        }
    }

    private void turnOn(CommandSender sender, String reason) {
        boolean was = state.on();
        Set<String> stay = new TreeSet<>();
        if (sender instanceof Player p) {
            stay.add(p.getName());
        }
        List<Player> online = List.copyOf(host.players());
        for (Player p : online) {
            // Admins über ein Rechte-Plugin (nicht Op) kämen nach einem Verbindungsabbruch nicht mehr herein: Beim
            // Beitritt zählen nur Operatoren und die Liste (Maintenance, Kopf).
            if (!p.isOp() && p.hasPermission("baumeister.admin")) {
                stay.add(p.getName());
            }
        }
        Maintenance.State s = Maintenance.on(state, reason, host.now(), who(sender), stay);
        Set<UUID> operators = Set.copyOf(host.operators());
        ops = operators;
        state = s;
        if (!was) {
            rejected.set(0);
        }
        save();
        int kicked = 0;
        for (Player p : online) {
            if (!Maintenance.mayEnter(s, p.getName(), p.getUniqueId(), operators)) {
                p.kickPlayer(Maintenance.kickText(s));
                kicked++;
            }
        }
        int stayed = online.size() - kicked;
        LOG.info("wartung | " + (was ? "grund_geändert" : "an") + " | von=" + who(sender) + " grund=" + s.reason()
                + " getrennt=" + kicked + " bleiben=" + stayed);
        String told = (was ? "Wartungsmodus läuft schon – Grund jetzt: " : "Wartungsmodus an: ") + s.reason() + ". "
                + kicked + " Spieler getrennt, " + stayed + " bleiben. Hinein dürfen: "
                + (s.allowed().isEmpty() ? "nur Operatoren" : "Operatoren und " + String.join(", ", s.allowed()))
                + ". Beenden: /bm wartung aus";
        tell(sender, online, s, operators, told);
    }

    private void turnOff(CommandSender sender) {
        Maintenance.State before = state;
        if (!before.on()) {
            Texts.info(sender, "Der Wartungsmodus ist nicht an.");
            return;
        }
        Maintenance.State s = Maintenance.off(before);
        state = s;
        save();
        int n = rejected.get();
        String took = Maintenance.duration(host.now() - before.sinceMs());
        LOG.info("wartung | aus | von=" + who(sender) + " dauer=" + took + " abgewiesen=" + n);
        tell(sender, List.copyOf(host.players()), s, ops, "Wartungsmodus aus nach " + took + ". " + n
                + (n == 1 ? " Beitrittsversuch wurde" : " Beitrittsversuche wurden") + " abgewiesen. Spieler können "
                + "wieder beitreten.");
    }

    private void list(CommandSender sender, boolean allow, String name) {
        Maintenance.State before = state;
        Maintenance.State s = allow ? Maintenance.allow(before, name) : Maintenance.deny(before, name);
        if (s == null) {
            Texts.info(sender, "Die Liste ist voll (" + Maintenance.MAX_ALLOWED + " Namen).");
            return;
        }
        if (s.allowed().equals(before.allowed())) {
            Texts.info(sender, allow ? name + " steht schon auf der Liste." : name + " steht nicht auf der Liste.");
            return;
        }
        state = s;
        save();
        LOG.info("wartung | " + (allow ? "erlaubt" : "verboten") + " | von=" + who(sender) + " name=" + name);
        Texts.info(sender, allow ? name + " darf während einer Wartung auf den Server."
                : name + " steht nicht mehr auf der Liste.");
        if (!allow && s.on()) {
            // Wer gerade online ist und nun nicht mehr hinein dürfte, soll auch nicht bleiben.
            Set<UUID> operators = Set.copyOf(host.operators());
            for (Player p : List.copyOf(host.players())) {
                if (p.getName().equalsIgnoreCase(name) && !Maintenance.mayEnter(s, p.getName(), p.getUniqueId(),
                        operators)) {
                    p.kickPlayer(Maintenance.kickText(s));
                }
            }
        }
    }

    /** Dem Absender und allen, die bleiben – wer gerade getrennt wurde, hat den Grund schon gelesen. */
    private static void tell(CommandSender sender, List<Player> online, Maintenance.State s, Set<UUID> operators,
            String text) {
        Texts.info(sender, text);
        for (Player p : online) {
            if (p != sender && Maintenance.mayEnter(s, p.getName(), p.getUniqueId(), operators)) {
                Texts.info(p, text);
            }
        }
    }

    /** Wer es war, für Anzeige und Log: Spielername, sonst Konsole bzw. RCON (so kommt das Server-Dashboard). */
    private static String who(CommandSender sender) {
        if (sender instanceof Player p) {
            return p.getName();
        }
        return sender instanceof org.bukkit.command.RemoteConsoleCommandSender ? "RCON (Dashboard)" : "Konsole";
    }

    private void save() {
        dirty = true;
        host.async(this::write);
    }

    private void write() {
        synchronized (writeLock) {
            if (!dirty) {
                return;
            }
            dirty = false;
            String json = Maintenance.toJson(state);
            try {
                Path tmp = file.resolveSibling(file.getFileName() + ".neu");
                Files.createDirectories(file.toAbsolutePath().getParent());
                Files.writeString(tmp, json, StandardCharsets.UTF_8);
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                writeError = null;
            } catch (IOException e) {
                // Wieder als offen merken: shutdown() versucht es beim Stoppen noch einmal.
                dirty = true;
                writeError = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                LOG.warning("wartung | schreibfehler | grund=" + writeError);
            }
        }
    }

    /** Beim Stoppen des Plugins: Was der Hintergrund noch nicht geschrieben hat, jetzt schreiben (siehe Kopf). */
    void shutdown() {
        write();
    }

    // ---------------------------------------------------------------- Server-Dashboard

    /** Teil „wartung“ der Statusdatei (DashboardStatus): Zustand, Liste, abgewiesene Verbindungen. Beliebiger Thread. */
    Map<String, Object> dashboard() {
        Maintenance.State s = state;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("an", s.on());
        m.put("grund", s.reason());
        m.put("seit_ms", s.sinceMs());
        m.put("von", s.by());
        m.put("erlaubt", List.copyOf(s.allowed()));
        m.put("abgewiesen", s.on() ? rejected.get() : 0);
        return m;
    }
}
