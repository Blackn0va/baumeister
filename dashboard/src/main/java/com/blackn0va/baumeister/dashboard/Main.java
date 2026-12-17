package com.blackn0va.baumeister.dashboard;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Einstieg. Aufrufe:
 * <pre>
 *   java -jar baumeister-dashboard.jar --konfig /etc/baumeister-dashboard/dashboard.properties
 *   java -jar baumeister-dashboard.jar --passwort-hash     (liest das Passwort aus stdin, schreibt die Hash-Zeile)
 * </pre>
 * Exitcodes: 0 sauber · 1 Laufzeitfehler · 64 falscher Aufruf · 78 Konfiguration unbrauchbar (wie beim Relay; die Unit
 * startet dann nicht endlos neu).
 */
public final class Main {

    static final int EXIT_USAGE = 64;
    static final int EXIT_CONFIG = 78;
    private static final Logger LOG = Logger.getLogger("dashboard");

    private Main() {
    }

    public static void main(String[] args) {
        // Eine Zeile je Meldung ohne Zeitstempel: journald setzt ihn selbst davor.
        System.setProperty("java.util.logging.SimpleFormatter.format", "%4$s %5$s%6$s%n");
        if (args.length == 1 && args[0].equals("--passwort-hash")) {
            System.exit(hashFromStdin());
        }
        if (args.length != 2 || !args[0].equals("--konfig")) {
            System.err.println("Aufruf: --konfig <dashboard.properties> | --passwort-hash");
            System.exit(EXIT_USAGE);
        }
        DashboardConfig cfg;
        try {
            cfg = DashboardConfig.load(Path.of(args[1]));
        } catch (IOException | IllegalArgumentException e) {
            LOG.severe("dashboard | konfig_fehler | grund=" + e);
            System.exit(EXIT_CONFIG);
            return;
        }
        try {
            run(cfg);
        } catch (IOException | GeneralSecurityException e) {
            LOG.log(Level.SEVERE, "dashboard | startfehler | grund=" + e.getMessage(), e);
            System.exit(e instanceof GeneralSecurityException ? EXIT_CONFIG : 1);
        }
    }

    static void run(DashboardConfig cfg) throws IOException, GeneralSecurityException {
        Clock clock = Clock.systemUTC();
        HostStats stats = new HostStats(Path.of("/proc"), Path.of("/sys"), cfg.disks());
        Rcon rcon = new Rcon("127.0.0.1", cfg.rconPort(), cfg.rconPassword(), Duration.ofSeconds(5));
        Dashboard dash = new Dashboard(cfg, clock, Commands.processes(), Commands.helper(cfg.helperSocket()), rcon,
                stats);
        Sessions sessions = new Sessions(clock, cfg.sessionIdle(), cfg.sessionMax(), 20);
        TokenStore tokens = new TokenStore(cfg.accessFile().resolveSibling("zeichen.properties"), clock);
        // Werkstatt im Zustandsordner des Dienstes (StateDirectory, /var/lib auf der Systemplatte). Ablage: je Datei
        // höchstens 512 MiB, zusammen 10 GiB – die Platte hat ~70 GB frei, Minecraft liegt auf der NVMe.
        Path state = cfg.accessFile().getParent();
        Workshop shop = new Workshop(new Werkstatt(state, clock),
                new Ablage(state.resolve("ablage"), clock, 512L << 20, 10L << 30),
                new Erreichbarkeit(state.resolve("erreichbarkeit.json"), clock));
        WebServer web = new WebServer(cfg, dash, sessions, new LoginThrottle(clock), tokens, shop);
        // Logbuch der Eingriffe (2026-12-16) im Zustandsordner. Der Start selbst ist der erste Eintrag: So sieht man
        // später, wann der Dienst neu kam (Einspielen, Rechner-Neustart, Absturz) und mit welcher Fassung.
        Logbuch logbuch = new Logbuch(state.resolve(Logbuch.DATEI), clock);
        String sha = dash.runningSha();
        logbuch.add("system", "dashboard", "start", sha.isEmpty() ? "" : "fassung=" + sha.substring(0, 12), 200, "", 0);
        web.logbuch(logbuch);
        Leitstand leitstand = new Leitstand(dash, clock, new Weltkarte(cfg.minecraftDir()),
                new Ereignisse(clock, cfg.minecraftDir().resolve("logs/latest.log"),
                        state.resolve("bekannte-spieler.txt"), cfg.minecraftDir().resolve("usercache.json")),
                new Metriken(state.resolve("metriken.txt")), new Spielerbuch(cfg.minecraftDir(), clock),
                new Spuren(state.resolve("spuren.txt")), new Spielerstand(state.resolve("spielerstand.json")));
        web.leitstand(leitstand);
        Automatik automatik = new Automatik(state.resolve("automatik.json"), Clock.systemDefaultZone(),
                leitstand.ereignisse, new Automatik.Quellen(() -> stats.snapshot(), dash::minecraftNow,
                        dash::servicesNow, () -> shop.erreichbarkeit().status(), () -> claudeAlarmData(dash),
                        () -> {
                            try {
                                return dash.schutz().status();
                            } catch (java.io.IOException e) {
                                return java.util.Map.of();  // unlesbar: kein Grief-Alarm aus dieser Datei
                            }
                        }, dash::opsNames, () -> dash.leistung().status(), () -> {
                            try {
                                return dash.backups();
                            } catch (java.io.IOException e) {
                                return java.util.Map.of();  // kein „ok“ → kein Urteil
                            }
                        }),
                new Automatik.Aktionen() {
                    @Override
                    public void neustartPlanen(int vorlaufS) throws Dashboard.UserError {
                        // Der tägliche Neustart ist ein Eingriff ohne Mensch am Knopf – gerade der soll im Logbuch
                        // stehen. Ansagen und Befehle des Zeitplans nicht: Sie laufen bis zu alle fünf Minuten und
                        // deckten alles andere zu; ins Logbuch kommt, wer den Zeitplan geändert hat.
                        int status = 500;
                        String meldung = "abgebrochen";
                        try {
                            dash.plan("minecraft", "neustart", vorlaufS, "automatik");
                            status = 200;
                            meldung = "";
                        } catch (Dashboard.UserError e) {
                            status = e.status;
                            meldung = e.getMessage();
                            throw e;
                        } finally {
                            logbuch.add("automatik", "automatik", "plan", "ziel=minecraft aktion=neustart vorlauf="
                                    + vorlaufS, status, meldung, 0);
                        }
                    }

                    @Override
                    public void berichtSchreiben(java.time.LocalDate tag) throws Dashboard.UserError, IOException {
                        shop.werkstatt().writeNote("dev01", "Bericht " + tag, leitstand.bericht(tag), false);
                    }

                    @Override
                    public String ansage(String text) throws Dashboard.UserError {
                        return dash.broadcast(text, "zeitplan");
                    }

                    @Override
                    public String befehl(String command) throws Dashboard.UserError {
                        return dash.console(command, "zeitplan");
                    }
                });
        automatik.alarmverlauf(new Alarmverlauf(state.resolve("alarmverlauf.json")));
        web.automatik(automatik);
        automatik.ausbau(() -> {
            try {
                return dash.ki().ausbau();
            } catch (Dashboard.UserError e) {
                return java.util.Map.of();  // Anbindung weg oder Ausbau aus: keine Meldung
            }
        });

        ScheduledExecutorService tick = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "dashboard-takt");
            t.setDaemon(true);
            return t;
        });
        tick.scheduleAtFixedRate(guarded(() -> stats.sample(clock.millis())), 0, 5, TimeUnit.SECONDS);
        tick.scheduleAtFixedRate(guarded(dash.planner()::tick), 1, 1, TimeUnit.SECONDS);
        tick.scheduleAtFixedRate(guarded(dash.leistung()::poll), 3, 5, TimeUnit.SECONDS);
        tick.scheduleAtFixedRate(guarded(dash.pregenQueue()::tick), 40, 30, TimeUnit.SECONDS);
        tick.scheduleAtFixedRate(guarded(shop.erreichbarkeit()::tick), 10, 5, TimeUnit.SECONDS);
        tick.scheduleAtFixedRate(guarded(leitstand.ereignisse::poll), 2, 2, TimeUnit.SECONDS);
        tick.scheduleAtFixedRate(guarded(leitstand::sampleMinute), 30, 60, TimeUnit.SECONDS);
        tick.scheduleAtFixedRate(guarded(leitstand::sampleTrail), 20, 15, TimeUnit.SECONDS);
        tick.scheduleAtFixedRate(guarded(leitstand::saveMetrics), 10, 10, TimeUnit.MINUTES);
        tick.scheduleAtFixedRate(guarded(automatik::tick), 45, 30, TimeUnit.SECONDS);
        tick.scheduleAtFixedRate(guarded(dash.downloads()::cleanUpTick), 5, 60, TimeUnit.MINUTES);
        web.start();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            web.stop();
            tick.shutdownNow();
            rcon.close();
            leitstand.saveMetrics();
            LOG.info("dashboard | beendet");
        }, "dashboard-ende"));
    }

    /**
     * Daten für die Claude-Alarme der Automatik: Monatsbudget aus der Anbindung, letzter Fehler des Claude-Wegs aus der
     * Statusdatei des Plugins. Fehlt etwas (Anbindung aus, Plugin ohne Statusdatei), fehlt nur der Schlüssel – kein
     * Alarm aus Unwissen.
     */
    static java.util.Map<String, Object> claudeAlarmData(Dashboard dash) {
        java.util.Map<String, Object> m = new java.util.LinkedHashMap<>();
        if (dash.ki().claudeStatus().get("stand") instanceof java.util.Map<?, ?> stand) {
            if (stand.get("ausgegeben_eur") instanceof Number n) {
                m.put("ausgegeben_eur", n);
            }
            if (stand.get("limit_eur") instanceof Number n) {
                m.put("limit_eur", n);
            }
        }
        try {
            if (dash.baumeister().status().get("claude") instanceof java.util.Map<?, ?> c
                    && c.get("letzter_fehler") instanceof String e) {
                m.put("plugin_fehler", e);
            }
        } catch (IOException e) {
            LOG.fine("dashboard | claude_alarm_ohne_plugin | grund=" + e.getMessage());
        }
        return m;
    }

    /** Takt-Aufgaben dürfen nie still sterben: scheduleAtFixedRate bricht nach der ersten Ausnahme ab. */
    private static Runnable guarded(Runnable r) {
        return () -> {
            try {
                r.run();
            } catch (RuntimeException e) {
                // Thread-Grenze: protokollieren und im nächsten Takt weiter.
                LOG.log(Level.WARNING, "dashboard | takt_fehler | grund=" + e, e);
            }
        };
    }

    private static int hashFromStdin() {
        try {
            BufferedReader r = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
            String line = r.readLine();
            if (line == null) {
                System.err.println("Kein Passwort auf stdin.");
                return EXIT_USAGE;
            }
            char[] pw = line.toCharArray();
            String problem = Passwords.problem(pw);
            if (!problem.isEmpty()) {
                System.err.println(problem);
                return EXIT_USAGE;
            }
            System.out.println(Passwords.hash(pw));
            Passwords.wipe(pw);
            return 0;
        } catch (IOException e) {
            System.err.println("stdin nicht lesbar: " + e.getMessage());
            return 1;
        }
    }
}
