package com.blackn0va.baumeister;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.event.server.ServerListPingEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Wartungsmodus am „Server“: Befehl, Trennen, Abweisen neuer Verbindungen, Serverliste, Datei über einen Neustart.
 * Ohne Server – Spieler und Konsole sind Stellvertreter (Proxy), die Ereignisse die echten Bukkit-Klassen.
 */
class MaintenanceServiceTest {

    @TempDir
    Path dir;

    /** Ein Spieler: Name, Kennung, Op, Rechte; merkt sich Trenn-Text und Nachrichten. */
    private static final class Fake {
        final String name;
        final UUID id = UUID.randomUUID();
        boolean op;
        final Set<String> rights = new HashSet<>();
        String kicked;
        final List<String> heard = new ArrayList<>();
        final Player player;

        Fake(String name) {
            this.name = name;
            this.player = (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[] {Player.class},
                    (proxy, m, a) -> switch (m.getName()) {
                        case "getName" -> name;
                        case "getUniqueId" -> id;
                        case "isOp" -> op;
                        case "hasPermission" -> op || rights.contains(String.valueOf(a[0]));
                        case "kickPlayer" -> {
                            kicked = String.valueOf(a[0]);
                            yield null;
                        }
                        case "sendMessage" -> {
                            heard.add(String.valueOf(a[0]));
                            yield null;
                        }
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> proxy == a[0];
                        case "toString" -> "Spieler " + name;
                        default -> throw new UnsupportedOperationException(m.getName());
                    });
        }
    }

    /** Der Server des Tests: wer online ist, wer Op ist, eine Uhr; „Hintergrund“ läuft sofort. */
    private final class World implements MaintenanceService.Host {
        final List<Fake> online = new ArrayList<>();
        /** Operatoren, die gerade nicht online sind. */
        final Set<UUID> offlineOps = new HashSet<>();
        long now = 1_765_886_400_000L;
        final List<Runnable> queued = new ArrayList<>();
        boolean hold;

        @Override
        public Collection<? extends Player> players() {
            return online.stream().filter(f -> f.kicked == null).map(f -> f.player).toList();
        }

        @Override
        public Set<UUID> operators() {
            Set<UUID> ids = new HashSet<>(offlineOps);
            online.stream().filter(f -> f.op).forEach(f -> ids.add(f.id));
            return ids;
        }

        @Override
        public void async(Runnable r) {
            if (hold) {
                queued.add(r);
            } else {
                r.run();
            }
        }

        @Override
        public long now() {
            return now;
        }
    }

    private final List<String> console = new ArrayList<>();
    private final CommandSender sender = (CommandSender) Proxy.newProxyInstance(CommandSender.class.getClassLoader(),
            new Class<?>[] {CommandSender.class}, (proxy, m, a) -> switch (m.getName()) {
                case "getName" -> "CONSOLE";
                case "hasPermission" -> true;
                case "sendMessage" -> {
                    console.add(String.valueOf(a[0]));
                    yield null;
                }
                case "hashCode" -> 1;
                case "equals" -> proxy == a[0];
                default -> throw new UnsupportedOperationException(m.getName());
            });

    private MaintenanceService service(World w) {
        MaintenanceService s = new MaintenanceService(w, dir.resolve(MaintenanceService.FILE));
        s.load();
        return s;
    }

    private static AsyncPlayerPreLoginEvent login(MaintenanceService s, String name, UUID id) throws Exception {
        AsyncPlayerPreLoginEvent e = new AsyncPlayerPreLoginEvent(name, InetAddress.getByName("192.168.178.20"), id,
                false);
        s.onPreLogin(e);
        return e;
    }

    private void run(MaintenanceService s, String... args) {
        String[] all = new String[args.length + 1];
        all[0] = "wartung";
        System.arraycopy(args, 0, all, 1, args.length);
        s.command(sender, "bm", all);
    }

    @Test
    void turningOnKicksEveryoneWithoutAccessAndKeepsOperatorsAndAdmins() throws Exception {
        World w = new World();
        Fake op = new Fake("Chef");
        op.op = true;
        Fake admin = new Fake("Heiko");
        admin.rights.add("baumeister.admin");
        Fake gast = new Fake("Gast");
        w.online.addAll(List.of(op, admin, gast));
        MaintenanceService s = service(w);
        assertEquals(AsyncPlayerPreLoginEvent.Result.ALLOWED, login(s, "Fremd", UUID.randomUUID()).getLoginResult(),
                "ohne Wartung kommt jeder herein");

        run(s, "an", "Update", "auf", "26.3");
        assertTrue(s.state().on());
        assertEquals("Update auf 26.3", s.state().reason());
        assertEquals("Konsole", s.state().by());
        assertTrue(gast.kicked != null && gast.kicked.contains("Update auf 26.3"), "Gast getrennt, mit Grund");
        assertEquals(null, op.kicked, "Operator bleibt");
        assertEquals(null, admin.kicked, "Admin über ein Rechte-Plugin bleibt");
        assertEquals(Set.of("heiko"), s.state().allowed(), "… und steht auf der Liste, damit er wiederkommen kann");
        assertTrue(console.getLast().contains("1 Spieler getrennt, 2 bleiben"), console.toString());
        assertTrue(admin.heard.stream().anyMatch(t -> t.contains("Wartungsmodus an")), "wer bleibt, erfährt es");
        assertTrue(gast.heard.isEmpty(), "wer getrennt wurde, hat den Grund im Trenn-Text");

        AsyncPlayerPreLoginEvent fremd = login(s, "Fremd", UUID.randomUUID());
        assertEquals(AsyncPlayerPreLoginEvent.Result.KICK_OTHER, fremd.getLoginResult());
        assertTrue(fremd.getKickMessage().contains("gewartet") && fremd.getKickMessage().contains("Update auf 26.3"));
        assertEquals(AsyncPlayerPreLoginEvent.Result.ALLOWED, login(s, "heiko", UUID.randomUUID()).getLoginResult(),
                "Liste gilt nach Namen");
        assertEquals(AsyncPlayerPreLoginEvent.Result.ALLOWED, login(s, "Chef", op.id).getLoginResult(), "Op");
        assertEquals(1, s.dashboard().get("abgewiesen"));

        ServerListPingEvent ping = new ServerListPingEvent("dev01", InetAddress.getByName("192.168.178.20"),
                "Willkommen", 2, 20);
        s.onPing(ping);
        assertTrue(ping.getMotd().contains("Wartungsmodus") && ping.getMotd().contains("Update auf 26.3"));

        run(s, "aus");
        assertFalse(s.state().on());
        assertEquals(AsyncPlayerPreLoginEvent.Result.ALLOWED, login(s, "Fremd", UUID.randomUUID()).getLoginResult());
        ServerListPingEvent danach = new ServerListPingEvent("dev01", InetAddress.getByName("192.168.178.20"),
                "Willkommen", 2, 20);
        s.onPing(danach);
        assertEquals("Willkommen", danach.getMotd(), "ohne Wartung bleibt die Serverliste, wie sie ist");
        assertTrue(console.getLast().contains("1 Beitrittsversuch wurde abgewiesen"), console.getLast());
        assertEquals(Set.of("heiko"), s.state().allowed(), "die Liste bleibt für das nächste Mal");
    }

    /** Gegenprobe 2026-12-16: onPreLogin ohne den Blick auf das bisherige Ergebnis → dieser Test rot. */
    @Test
    void someoneAlreadyRejectedKeepsThatReason() throws Exception {
        World w = new World();
        MaintenanceService s = service(w);
        run(s, "an");
        AsyncPlayerPreLoginEvent e = new AsyncPlayerPreLoginEvent("Gebannt", InetAddress.getByName("192.168.178.21"),
                UUID.randomUUID(), false);
        e.disallow(AsyncPlayerPreLoginEvent.Result.KICK_BANNED, "Du bist gebannt.");
        s.onPreLogin(e);
        assertEquals(AsyncPlayerPreLoginEvent.Result.KICK_BANNED, e.getLoginResult());
        assertEquals("Du bist gebannt.", e.getKickMessage());
        assertEquals(0, s.dashboard().get("abgewiesen"), "zählt nicht als von der Wartung abgewiesen");
    }

    @Test
    void stateSurvivesARestartAndABrokenFileMeansClosed() throws Exception {
        World w = new World();
        MaintenanceService s = service(w);
        run(s, "erlauben", "Lotte");
        run(s, "an", "Welt", "zurückspielen");
        Path file = dir.resolve(MaintenanceService.FILE);
        assertTrue(Files.readString(file, StandardCharsets.UTF_8).contains("\"an\":true"));

        MaintenanceService again = service(new World());
        assertTrue(again.state().on(), "gerade der Neustart gehört zur Wartung");
        assertEquals("Welt zurückspielen", again.state().reason());
        assertEquals(Set.of("lotte"), again.state().allowed());
        assertEquals(AsyncPlayerPreLoginEvent.Result.KICK_OTHER, login(again, "Gast", UUID.randomUUID())
                .getLoginResult());
        assertEquals(AsyncPlayerPreLoginEvent.Result.ALLOWED, login(again, "Lotte", UUID.randomUUID())
                .getLoginResult());

        Files.writeString(file, "{\"an\": fals", StandardCharsets.UTF_8);
        MaintenanceService broken = service(new World());
        assertTrue(broken.state().on(), "unlesbar = zu (fail-closed)");
        assertTrue(broken.state().reason().contains("unlesbar"));
        assertEquals("{\"an\": fals", Files.readString(file, StandardCharsets.UTF_8), "die kaputte Datei bleibt liegen");
        run(broken, "aus");
        assertFalse(service(new World()).state().on(), "„aus“ schreibt wieder eine lesbare Datei");

        Files.writeString(file, "x".repeat(Maintenance.MAX_FILE + 1), StandardCharsets.UTF_8);
        assertTrue(service(new World()).state().on(), "zu große Datei wird nicht gelesen");
        Files.delete(file);
        assertFalse(service(new World()).state().on(), "ohne Datei: aus");
    }

    /**
     * „wartung an“ und sofort „stop“: Der Hintergrund kommt nicht mehr dran, also schreibt shutdown() selbst.
     * Gegenprobe 2026-12-16: shutdown() leer → nach dem Neustart war der Server offen (Test rot).
     */
    @Test
    void shutdownWritesWhatTheBackgroundDidNotGetTo() throws Exception {
        World w = new World();
        w.hold = true;
        MaintenanceService s = service(w);
        run(s, "an", "Neustart");
        assertFalse(Files.exists(dir.resolve(MaintenanceService.FILE)), "Hintergrund hat noch nicht geschrieben");
        s.shutdown();
        assertTrue(service(new World()).state().on());
        // Der verspätete Hintergrund-Schreiber findet nichts mehr zu tun und überschreibt nichts Neueres.
        run(s, "aus");
        s.shutdown();
        w.queued.forEach(Runnable::run);
        assertFalse(service(new World()).state().on());
    }

    @Test
    void theTickKicksWhoSlippedInAndRefreshesOperators() throws Exception {
        World w = new World();
        Fake op = new Fake("Chef");
        op.op = true;
        w.online.add(op);
        MaintenanceService s = service(w);
        s.tick();
        run(s, "an");
        Fake spät = new Fake("Schnell");
        w.online.add(spät);
        s.tick();
        assertTrue(spät.kicked != null, "kam am Abweisen vorbei (Verbindung während des Starts) und wird getrennt");
        assertEquals(null, op.kicked);
        Fake neuerOp = new Fake("Neu");
        assertEquals(AsyncPlayerPreLoginEvent.Result.KICK_OTHER, login(s, "Neu", neuerOp.id).getLoginResult());
        w.offlineOps.add(neuerOp.id);
        s.tick();
        assertEquals(AsyncPlayerPreLoginEvent.Result.ALLOWED, login(s, "Neu", neuerOp.id).getLoginResult(),
                "frisch vergebenes Op gilt nach dem nächsten Takt");
        op.op = false;
        s.tick();
        assertTrue(op.kicked != null, "wer sein Op verliert und nicht auf der Liste steht, bleibt nicht");
    }

    @Test
    void listCommandsValidateAndRemovingSomeoneOnlineKicksHim() {
        World w = new World();
        Fake lotte = new Fake("Lotte");
        w.online.add(lotte);
        MaintenanceService s = service(w);
        run(s, "erlauben", "a b");
        assertTrue(console.getLast().contains("<Spielername>"), console.getLast());
        run(s, "erlauben", "../../etc/passwd");
        assertTrue(console.getLast().contains("<Spielername>"));
        assertEquals(Set.of(), s.state().allowed());
        run(s, "erlauben", "Lotte");
        run(s, "erlauben", "LOTTE");
        assertTrue(console.getLast().contains("steht schon auf der Liste"));
        run(s, "an");
        assertEquals(null, lotte.kicked, "steht auf der Liste");
        run(s, "verbieten", "lotte");
        assertTrue(lotte.kicked != null, "von der Liste genommen und online: getrennt");
        run(s, "verbieten", "lotte");
        assertTrue(console.getLast().contains("steht nicht auf der Liste"));
        run(s, "unsinn");
        assertTrue(console.getLast().contains("erlauben <Name>"), "Unbekanntes zeigt die Hilfe");
        run(s);
        assertTrue(console.getLast().contains("Wartungsmodus an"), "ohne Wort: Status");
    }

    @Test
    void aPlayerWhoTurnsItOnIsOnTheListAndTheDashboardSeesTheState() {
        World w = new World();
        Fake admin = new Fake("Heiko");
        admin.rights.add("baumeister.admin");
        w.online.add(admin);
        MaintenanceService s = service(w);
        s.command(admin.player, "bm", new String[] {"wartung", "an", "§cUmbau"});
        assertEquals("Heiko", s.state().by());
        assertEquals("Umbau", s.state().reason(), "Farbcodes aus dem Grund entfernt");
        assertEquals(Set.of("heiko"), s.state().allowed());
        Map<String, Object> d = s.dashboard();
        assertEquals(true, d.get("an"));
        assertEquals("Umbau", d.get("grund"));
        assertEquals(List.of("heiko"), d.get("erlaubt"));
        assertEquals(w.now, d.get("seit_ms"));
        assertEquals(0, d.get("abgewiesen"));
    }
}
