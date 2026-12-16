package com.blackn0va.baumeister.claude;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.logging.Logger;
import java.util.regex.Pattern;

/**
 * Ausbau per Cloud-Agent (2026-12-13, Wunsch: „mit dem Claude-Guthaben vom Dashboard aus das Dashboard erweitern“).
 *
 * Ablauf: Wunsch aus dem Dashboard → Managed-Agents-Session in Anthropics Cloud (eigener Container, Repo von GitHub
 * geklont, JDK und Maven darin) → der Agent setzt um, baut, testet und schiebt einen Zweig ausbau/&lt;id&gt; → wir legen
 * den Pull Request an. Gemergt wird nur von Hand (Nutzer); eingespielt wie bisher.
 *
 * Warum der Agent nicht selbst einspielt: Code, der sich selbst auf dev01 bringt, wäre ein Einfallstor – wer einen
 * Wunsch eintippen kann, hätte sonst Code auf dem Server. Die Freigabe ist der Merge (OWASP A08, Software- und
 * Datenintegrität).
 *
 * Geld: Jede Session bekommt eine harte Obergrenze (budget, USD, von Anthropic durchgesetzt). Genau diese Obergrenze
 * wird vorher im Monatsbudget reserviert (fail-closed: reicht es nicht, startet nichts) und nach dem Ende durch die
 * echten Kosten (usage.list_cost) ersetzt.
 *
 * Schutz von main: Vor dem Start merken wir uns den Stand von main; ändert er sich während des Laufs, steht im Lauf
 * eine Warnung. Der Agent darf laut Auftrag nur seinen Zweig schieben – das GitHub-Zeichen ist aber das des
 * Nutzers, eine Regel auf GitHub ist die eigentliche Schranke (Gedächtnis: Branch-Schutz auf main).
 *
 * Das GitHub-Zeichen liegt nie im Container: Die API reicht es über ihren Git-Proxy weiter (Doku Managed Agents,
 * GitHub-Repositories). Hier wird es nur für die eigenen Aufrufe an api.github.com gebraucht.
 *
 * Threads: alles synchronized. Fehler: Failure mit deutschem Text; Cloud-/GitHub-Fehler beim Abfragen landen im
 * Lauf („fehler“), nicht als Ausnahme beim Aufrufer.
 */
final class Ausbau {

    static final int MIN_WISH = 10;
    static final int MAX_WISH = 4000;
    static final int MIN_USD = 1;
    /**
     * Wählbare Modelle für den Ausbau (2026-12-16). Vorher lief jeder Lauf fest auf claude-opus-5-5 – für große Umbauten
     * war das stärkste Modell nicht zu haben. Feste Liste statt freier Eingabe: Was hier nicht steht, kommt nie an die
     * API (kein Modell ohne Listenpreis, sonst lehnt die Session das Budget mit 400 ab). Mythos fehlt bewusst – nur für
     * verifizierte Organisationen. Gegenstück im Dashboard: KiLink.AUSBAU_MODELLE und ausbau.js – synchron halten.
     */
    static final List<String> MODELLE = List.of("claude-fable-5-2", "claude-opus-5-5", "claude-sonnet-5-5");
    static final String MODELL_VORGABE = "claude-opus-5-5";
    /** Denkaufwand je Lauf; „high“ ist die Vorgabe der Modelle, xhigh/max denken länger und kosten mehr. */
    static final List<String> AUFWAND = List.of("high", "xhigh", "max");
    static final String AUFWAND_VORGABE = "high";
    static final int MAX_USD = 50;
    /** Seltener abfragen kostet nichts – die Seite fragt alle paar Sekunden. */
    static final long REFRESH_MS = 15_000;
    static final int KEEP_RUNS = 50;
    static final Pattern REPO = Pattern.compile("[A-Za-z0-9_.-]{1,64}/[A-Za-z0-9_.-]{1,100}");
    private static final Logger LOG = Logger.getLogger("claude");
    private static final DateTimeFormatter ID = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    /** Was ein Abruf der Session liefert. stop: Grund des letzten Stillstands (end_turn, budget_reached …) oder "". */
    record Info(String status, String stop, long costCents, List<String> messages) {
    }

    /** Anthropics Managed Agents – im Betrieb das SDK (SdkCloud), im Test ein Fake. */
    interface Cloud {
        /** Session starten; gibt die Session-ID zurück. */
        String start(String title, String prompt, String branch, long budgetCents, String model, String effort)
                throws Exception;

        Info info(String sessionId) throws Exception;

        void interrupt(String sessionId) throws Exception;
    }

    /**
     * Was eingespielt wird (2026-12-13). Vorher gab es nur das Dashboard aus pruefen.yml; seit plugin.yml baut GitHub
     * auch das Plugin und legt es auf main ab. Je Art: Workflow, Präfix des Artefakt-Namens und der erlaubte Name des
     * JARs darin – ein Artefakt der einen Art wird nie als die andere angenommen (Präfix und Dateiname).
     */
    enum Art {
        DASHBOARD("pruefen.yml", "baumeister-dashboard-", java.util.regex.Pattern.compile("baumeister-dashboard\\.jar")),
        PLUGIN("plugin.yml", "baumeister-plugin-",
                java.util.regex.Pattern.compile("Baumeister-[0-9][0-9A-Za-z.+_-]{0,40}\\.jar"));

        final String workflow;
        final String prefix;
        final java.util.regex.Pattern jar;

        Art(String workflow, String prefix, java.util.regex.Pattern jar) {
            this.workflow = workflow;
            this.prefix = prefix;
            this.jar = jar;
        }
    }

    /** Neuester grüner Lauf auf main mit seinem Artefakt. digest: „sha256:…“ des ZIPs laut GitHub. */
    record Build(long runId, String commit, String message, String time, long artifactId, long size, String digest) {
    }

    /** GitHub-REST – im Betrieb GitHubRest, im Test ein Fake. */
    interface Git {
        /** Neuester erfolgreicher Lauf des Workflows der Art auf main mit Artefakt; leer, wenn keiner da ist. */
        Optional<Build> latestBuild(Art art) throws Exception;

        /**
         * ZIP des Artefakts – nur, wenn es zu einem Lauf auf main dieses Repos gehört, nicht abgelaufen ist und die
         * SHA-256 des Downloads zum digest von GitHub passt (sonst Ausnahme).
         */
        byte[] artifactZip(Art art, long artifactId) throws Exception;

        String headSha(String branch) throws Exception;

        boolean branchExists(String branch) throws Exception;

        /** Pull Request anlegen (oder den vorhandenen finden); gibt die Adresse zurück. */
        String pullRequest(String branch, String title, String body) throws Exception;

        /** Zustand eines Pull Requests. mergeable null = GitHub rechnet noch. */
        PullState pullState(int number) throws Exception;

        /** Ergebnisse aller Prüfläufe (check runs) eines Commits; null-Eintrag = noch nicht fertig. */
        List<String> checkConclusions(String sha) throws Exception;

        /** Squash-Merge, nur wenn der Kopf noch {@code sha} ist; gibt den Merge-Commit zurück. */
        String merge(int number, String sha, String title) throws Exception;
    }

    record PullState(String state, boolean merged, Boolean mergeable, String headRef, String headSha, String title) {
    }

    private final Path file;
    private final Clock clock;
    private final Budget budget;
    private final Optional<Cloud> cloud;
    private final Optional<Git> git;
    /**
     * API-Schlüssel da? Getrennt von cloud, denn die Cloud-Anbindung entsteht nur mit Schlüssel UND GitHub-Zeichen.
     * Vorher (2026-12-13, live auf dev01) meldete missing() ohne Zeichen „Kein Claude-API-Schlüssel“ – falsche Ursache.
     */
    private final boolean keyPresent;
    private final List<Map<String, Object>> runs = new ArrayList<>();
    private long lastRefresh;

    Ausbau(Path file, Clock clock, Budget budget, Optional<Cloud> cloud, Optional<Git> git) throws IOException {
        this(file, clock, budget, cloud, git, cloud.isPresent());
    }

    Ausbau(Path file, Clock clock, Budget budget, Optional<Cloud> cloud, Optional<Git> git, boolean keyPresent)
            throws IOException {
        this.keyPresent = keyPresent;
        this.file = file;
        this.clock = clock;
        this.budget = budget;
        this.cloud = cloud;
        this.git = git;
        load();
    }

    /** Bereit? Ohne API-Schlüssel oder ohne GitHub-Zeichen bleibt der Ausbau aus (fail-closed). */
    synchronized String missing() {
        if (!keyPresent) {
            return "Kein Claude-API-Schlüssel hinterlegt.";
        }
        if (git.isEmpty() || cloud.isEmpty()) {
            return "Kein GitHub-Zeichen hinterlegt (/etc/baumeister-claude/github.token, nur dieses Repo, Contents "
                    + "und Pull requests: Lesen und Schreiben).";
        }
        return "";
    }

    synchronized Map<String, Object> start(String wish, long usd) throws ClaudeService.Failure, IOException {
        return start(wish, usd, null, null);
    }

    /** Wie {@link #start(String, long)}, mit Modell und Denkaufwand; leer oder null = Vorgabe. */
    synchronized Map<String, Object> start(String wish, long usd, String model, String effort)
            throws ClaudeService.Failure, IOException {
        String m = model == null || model.isBlank() ? MODELL_VORGABE : model;
        String e = effort == null || effort.isBlank() ? AUFWAND_VORGABE : effort;
        if (!MODELLE.contains(m)) {
            throw new ClaudeService.Failure(400, "Modell nicht erlaubt (" + String.join(", ", MODELLE) + ").");
        }
        if (!AUFWAND.contains(e)) {
            throw new ClaudeService.Failure(400, "Aufwand nur " + String.join(", ", AUFWAND) + ".");
        }
        String why = missing();
        if (!why.isEmpty()) {
            throw new ClaudeService.Failure(503, "Ausbau aus: " + why);
        }
        String w = wish == null ? "" : wish.strip();
        if (w.length() < MIN_WISH || w.length() > MAX_WISH) {
            throw new ClaudeService.Failure(400, "Wunsch " + MIN_WISH + " bis " + MAX_WISH + " Zeichen.");
        }
        if (w.chars().anyMatch(c -> c < 0x20 && c != '\n' && c != '\t')) {
            throw new ClaudeService.Failure(400, "Steuerzeichen im Wunsch.");
        }
        if (usd < MIN_USD || usd > MAX_USD) {
            throw new ClaudeService.Failure(400, "Obergrenze " + MIN_USD + " bis " + MAX_USD + " US-Dollar.");
        }
        if (runs.stream().anyMatch(r -> !Boolean.TRUE.equals(r.get("fertig")))) {
            throw new ClaudeService.Failure(409, "Es läuft schon ein Ausbau – erst abwarten oder anhalten.");
        }
        long cents = usd * 100;
        long reserved = budget.usdCentsToMicro(cents);
        Optional<String> refused = budget.reserve(reserved);
        if (refused.isPresent()) {
            throw new ClaudeService.Failure(402, refused.get());
        }
        String id = ID.format(clock.instant().atZone(ZoneId.of("UTC")));
        String branch = "ausbau/" + id;
        Map<String, Object> run = new LinkedHashMap<>();
        run.put("id", id);
        run.put("wunsch", w);
        run.put("zweig", branch);
        run.put("start_ms", clock.millis());
        run.put("obergrenze_usd", usd);
        run.put("modell", m);
        run.put("aufwand", e);
        run.put("reserviert_mikro", reserved);
        run.put("status", "startet");
        run.put("fertig", false);
        try {
            run.put("main_vorher", git.get().headSha("main"));
            String sid = cloud.get().start("Ausbau " + id, prompt(w, branch), branch, cents, m, e);
            run.put("session", sid);
            run.put("status", "running");
        } catch (Exception ex) {
            // Start gescheitert: Reservierung zurück, Lauf als Fehler stehen lassen (sichtbar im Dashboard).
            budget.settle(reserved, 0);
            run.put("status", "fehler");
            run.put("fehler", kurz(ex));
            run.put("fertig", true);
            run.put("abgerechnet", true);
            LOG.warning("claude | ausbau_start_fehler | id=" + id + " grund=" + ex);
        }
        runs.add(0, run);
        trim();
        save();
        LOG.info("claude | ausbau_start | id=" + id + " obergrenze_usd=" + usd + " modell=" + m + " aufwand=" + e
                + " zeichen=" + w.length());
        return run;
    }

    /** Alle Läufe; laufende werden höchstens alle REFRESH_MS bei der Cloud nachgefragt. */
    synchronized List<Map<String, Object>> list() throws IOException {
        long now = clock.millis();
        if (now - lastRefresh >= REFRESH_MS) {
            lastRefresh = now;
            boolean changed = false;
            for (Map<String, Object> r : runs) {
                if (!Boolean.TRUE.equals(r.get("fertig")) && r.get("session") instanceof String sid) {
                    changed |= refresh(r, sid);
                }
            }
            changed |= syncMerged(now);
            if (changed) {
                save();
            }
        }
        return runs.stream().map(LinkedHashMap::new).map(m -> (Map<String, Object>) m).toList();
    }

    /** Wie oft je Lauf nachgesehen wird, ob sein PR inzwischen auf GitHub gemergt wurde. */
    static final long PR_SYNC_MS = 5 * 60_000L;

    /**
     * PRs, die auf GitHub (oder per gh) gemergt oder geschlossen wurden, als solche markieren (2026-12-13). Vorher
     * kannte nur merge() den Zustand – PR #1 und #2 waren gemergt, das Dashboard bot trotzdem „Mergen“ an. Höchstens
     * die fünf neuesten offenen Läufe, je Lauf alle PR_SYNC_MS; ein GitHub-Fehler ändert nichts (nur Anzeige).
     */
    private boolean syncMerged(long now) {
        if (git.isEmpty()) {
            return false;
        }
        boolean changed = false;
        int checked = 0;
        for (Map<String, Object> r : runs) {
            if (checked >= 5) {
                break;
            }
            if (!Boolean.TRUE.equals(r.get("fertig")) || r.get("gemergt") != null || r.get("geschlossen") != null
                    || !(r.get("pr") instanceof String url)) {
                continue;
            }
            long last = r.get("pr_geprüft_ms") instanceof Number n ? n.longValue() : 0;
            if (now - last < PR_SYNC_MS) {
                continue;
            }
            java.util.regex.Matcher m = PR_URL.matcher(url);
            if (!m.matches()) {
                continue;
            }
            checked++;
            r.put("pr_geprüft_ms", now);
            changed = true;
            try {
                PullState p = git.get().pullState(Integer.parseInt(m.group(1)));
                if (p.merged()) {
                    r.put("gemergt", "auf GitHub");
                } else if (!"open".equals(p.state())) {
                    r.put("geschlossen", true);
                }
            } catch (Exception e) {
                LOG.fine("claude | ausbau_pr_abgleich | id=" + r.get("id") + " grund=" + kurz(e));
            }
        }
        return changed;
    }

    private boolean refresh(Map<String, Object> r, String sid) throws IOException {
        Info info;
        try {
            info = cloud.get().info(sid);
        } catch (Exception e) {
            r.put("fehler", kurz(e));
            return true;
        }
        r.remove("fehler");
        r.put("status", info.status());
        r.put("stopp", info.stop());
        r.put("kosten_cent", info.costCents());
        r.put("nachrichten", info.messages());
        boolean done = info.status().equals("terminated")
                || info.status().equals("idle") && List.of("end_turn", "budget_reached", "retries_exhausted")
                        .contains(info.stop());
        if (!done) {
            return true;
        }
        r.put("fertig", true);
        r.put("ende_ms", clock.millis());
        if (!Boolean.TRUE.equals(r.get("abgerechnet"))) {
            budget.settle(((Number) r.get("reserviert_mikro")).longValue(), budget.usdCentsToMicro(info.costCents()));
            r.put("abgerechnet", true);
        }
        String branch = (String) r.get("zweig");
        try {
            String main = git.get().headSha("main");
            if (r.get("main_vorher") instanceof String before && !before.equals(main)) {
                r.put("warnung", "main hat sich während des Laufs geändert (" + before.substring(0, 7) + " → "
                        + main.substring(0, 7) + ") – prüfen, ob das der Agent war.");
            }
            if (git.get().branchExists(branch)) {
                String last = info.messages().isEmpty() ? "" : info.messages().get(info.messages().size() - 1);
                r.put("pr", git.get().pullRequest(branch, title((String) r.get("wunsch")), body(r, last)));
            } else {
                r.put("ergebnis", "Kein Zweig geschoben – keine Änderung (siehe letzte Nachricht).");
            }
        } catch (Exception e) {
            r.put("fehler", "GitHub: " + kurz(e));
        }
        LOG.info("claude | ausbau_ende | id=" + r.get("id") + " status=" + info.status() + " stopp=" + info.stop()
                + " kosten_cent=" + info.costCents() + " pr=" + (r.get("pr") != null));
        return true;
    }

    synchronized String stop(String id) throws ClaudeService.Failure {
        for (Map<String, Object> r : runs) {
            if (r.get("id").equals(id) && !Boolean.TRUE.equals(r.get("fertig")) && r.get("session") instanceof String s) {
                try {
                    cloud.orElseThrow().interrupt(s);
                } catch (Exception e) {
                    throw new ClaudeService.Failure(502, "Anhalten fehlgeschlagen: " + kurz(e));
                }
                LOG.info("claude | ausbau_stopp | id=" + id);
                return "Angehalten – der Agent beendet den laufenden Schritt.";
            }
        }
        throw new ClaudeService.Failure(404, "Kein laufender Ausbau mit dieser Kennung.");
    }

    private static final java.util.regex.Pattern PR_URL = java.util.regex.Pattern.compile(
            "https://github\\.com/[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+/pull/(\\d{1,7})");

    /**
     * Pull Request eines fertigen Laufs mergen (2026-12-13). Vorher ging das nur auf GitHub oder per gh – der Ausbau
     * war vom Dashboard aus nicht zu Ende zu bringen. Fail-closed, jede Bedingung einzeln: Lauf fertig und mit PR, PR
     * offen und sein Zweig ist der des Laufs (kein fremder PR über eine gefälschte Adresse), GitHub meldet mergeable,
     * mindestens ein Prüflauf und alle erfolgreich (success, neutral, skipped). Gemergt wird genau der geprüfte Kopf
     * (sha) – schiebt jemand dazwischen nach, lehnt GitHub ab (409). Squash wie bei den PRs bisher.
     */
    synchronized String merge(String id) throws ClaudeService.Failure, IOException {
        if (git.isEmpty()) {
            throw new ClaudeService.Failure(503, "Kein GitHub-Zeichen hinterlegt.");
        }
        Map<String, Object> run = runs.stream().filter(r -> r.get("id").equals(id)).findFirst()
                .orElseThrow(() -> new ClaudeService.Failure(404, "Kein Lauf mit dieser Kennung."));
        if (!Boolean.TRUE.equals(run.get("fertig")) || !(run.get("pr") instanceof String url)) {
            throw new ClaudeService.Failure(409, "Der Lauf ist nicht fertig oder hat keinen Pull Request.");
        }
        if (run.get("gemergt") != null) {
            throw new ClaudeService.Failure(409, "Schon gemergt.");
        }
        java.util.regex.Matcher m = PR_URL.matcher(url);
        if (!m.matches()) {
            throw new ClaudeService.Failure(409, "Adresse des Pull Requests unbekannt.");
        }
        int number = Integer.parseInt(m.group(1));
        String sha;
        try {
            PullState p = git.get().pullState(number);
            if (p.merged()) {
                run.put("gemergt", "auf GitHub");
                save();
                throw new ClaudeService.Failure(409, "Auf GitHub schon gemergt.");
            }
            if (!"open".equals(p.state())) {
                throw new ClaudeService.Failure(409, "Der Pull Request ist geschlossen.");
            }
            if (!run.get("zweig").equals(p.headRef())) {
                throw new ClaudeService.Failure(409, "Der Pull Request gehört nicht zu diesem Lauf.");
            }
            if (p.mergeable() == null) {
                throw new ClaudeService.Failure(409, "GitHub prüft noch, ob der Pull Request passt – gleich nochmal.");
            }
            if (!p.mergeable()) {
                throw new ClaudeService.Failure(409, "Konflikt mit main – so nicht mergebar.");
            }
            List<String> checks = git.get().checkConclusions(p.headSha());
            if (checks.isEmpty()) {
                throw new ClaudeService.Failure(409, "Noch keine Prüfung gelaufen (GitHub Actions).");
            }
            if (checks.stream().anyMatch(java.util.Objects::isNull)) {
                throw new ClaudeService.Failure(409, "Prüfungen laufen noch – erst abwarten.");
            }
            if (!checks.stream().allMatch(c -> List.of("success", "neutral", "skipped").contains(c))) {
                throw new ClaudeService.Failure(409, "Mindestens eine Prüfung ist rot – nicht gemergt.");
            }
            sha = git.get().merge(number, p.headSha(), p.title() + " (#" + number + ")");
        } catch (ClaudeService.Failure f) {
            throw f;
        } catch (Exception e) {
            throw new ClaudeService.Failure(502, "GitHub: " + kurz(e));
        }
        run.put("gemergt", sha);
        run.put("gemergt_ms", clock.millis());
        save();
        LOG.info("claude | ausbau_gemergt | id=" + id + " pr=" + number + " commit=" + sha);
        return "Gemergt als " + sha.substring(0, Math.min(7, sha.length())) + ". GitHub baut jetzt – danach unten einspielen.";
    }

    /** Höchste Größe eines Dashboard-JARs (heute ~460 KB) – Schutz vor einem aufgeblähten oder fremden Artefakt. */
    static final int MAX_JAR = 30 * 1024 * 1024;

    /** Neueste gebaute Fassung (Einspielen nach dem Merge, 2026-12-13). */
    synchronized Map<String, Object> build() throws ClaudeService.Failure {
        return build(Art.DASHBOARD);
    }

    synchronized Map<String, Object> build(Art art) throws ClaudeService.Failure {
        if (git.isEmpty()) {
            throw new ClaudeService.Failure(503, "Kein GitHub-Zeichen hinterlegt.");
        }
        Map<String, Object> m = new LinkedHashMap<>();
        try {
            Optional<Build> b = git.get().latestBuild(art);
            m.put("vorhanden", b.isPresent());
            b.ifPresent(x -> {
                m.put("lauf", x.runId());
                m.put("commit", x.commit());
                m.put("nachricht", x.message());
                m.put("zeit", x.time());
                m.put("artefakt", x.artifactId());
                m.put("größe", x.size());
            });
            m.put("main", git.get().headSha("main"));
        } catch (Exception e) {
            throw new ClaudeService.Failure(502, "GitHub: " + kurz(e));
        }
        return m;
    }

    /**
     * JAR aus dem Artefakt holen und prüfen: ZIP passt zum digest (GitHubRest), darin genau baumeister-dashboard.jar
     * und baumeister-dashboard.jar.sha256, die Prüfsumme stimmt. Antwort: jar_base64 und sha256 – das Dashboard prüft
     * beides noch einmal, bevor der Helfer einspielt (doppelt, weil die Anbindung ein eigener Dienst ist).
     */
    synchronized Map<String, Object> fetch(long artifactId) throws ClaudeService.Failure {
        return fetch(Art.DASHBOARD, artifactId);
    }

    synchronized Map<String, Object> fetch(Art art, long artifactId) throws ClaudeService.Failure {
        if (git.isEmpty()) {
            throw new ClaudeService.Failure(503, "Kein GitHub-Zeichen hinterlegt.");
        }
        byte[] zip;
        try {
            zip = git.get().artifactZip(art, artifactId);
        } catch (Exception e) {
            String m = kurz(e);
            throw new ClaudeService.Failure(502, m.contains("403") ? "GitHub verweigert den Download – das Zeichen "
                    + "braucht zusätzlich „Actions: Read“." : "Artefakt: " + m);
        }
        byte[] jar = null;
        String sum = null;
        String name = null;
        try (java.util.zip.ZipInputStream in = new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(zip))) {
            java.util.zip.ZipEntry e;
            while ((e = in.getNextEntry()) != null) {
                byte[] b = in.readNBytes(MAX_JAR + 1);
                if (b.length > MAX_JAR) {
                    throw new ClaudeService.Failure(502, "JAR im Artefakt zu groß.");
                }
                String n = e.getName();
                // Genau ein JAR mit dem Namen der Art und seine .sha256 – sonst nichts (kein Pfad, kein Zweit-JAR).
                if (jar == null && art.jar.matcher(n).matches()) {
                    jar = b;
                    name = n;
                } else if (sum == null && n.endsWith(".sha256") && art.jar.matcher(n.substring(0, n.length() - 7))
                        .matches()) {
                    sum = new String(b, StandardCharsets.US_ASCII).strip();
                    if (name != null && !n.equals(name + ".sha256")) {
                        throw new ClaudeService.Failure(502, "Prüfsummendatei gehört zu einem anderen JAR: " + n);
                    }
                } else {
                    throw new ClaudeService.Failure(502, "Unerwartete Datei im Artefakt: " + n);
                }
            }
        } catch (IOException e) {
            throw new ClaudeService.Failure(502, "Artefakt ist kein lesbares ZIP.");
        }
        if (jar == null || sum == null) {
            throw new ClaudeService.Failure(502, "Artefakt unvollständig (JAR oder Prüfsumme fehlt).");
        }
        String hex = sha256(jar);
        // sha256sum schreibt „<hex>  <datei>“ – Hash UND Dateiname müssen passen.
        if (!sum.equals(hex + "  " + name) && !sum.equals(hex + " *" + name)) {
            throw new ClaudeService.Failure(502, "Prüfsumme des JARs passt nicht zur Datei im Artefakt.");
        }
        LOG.info("claude | fassung_geholt | art=" + art.name().toLowerCase(java.util.Locale.ROOT) + " artefakt="
                + artifactId + " sha256=" + hex.substring(0, 12) + " bytes="
                + jar.length);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("sha256", hex);
        m.put("datei", name);
        m.put("jar_base64", java.util.Base64.getEncoder().encodeToString(jar));
        return m;
    }

    static String sha256(byte[] b) {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(b));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 fehlt in der JVM", e);
        }
    }

    /** Auftrag an den Agenten. Rein, testbar. */
    static String prompt(String wish, String branch) {
        return "Wunsch des Server-Admins für den Minecraft-Server (Dashboard in dashboard/, Plugin in src/):\n\n"
                + wish
                + "\n\nArbeite im Zweig " + branch + " (git switch -c " + branch + "). Setze den Wunsch um, baue und "
                + "teste jeden Teil, den du änderst – Dashboard: mvn -q -f dashboard/pom.xml package; Plugin: "
                + "bash lib/holen.sh && mvn -q package (alle Tests müssen grün sein) –, committe auf Deutsch "
                + "im Stil Conventional Commits und schiebe NUR diesen Zweig (git push -u origin " + branch + "). "
                + "Schreibe als letzte Nachricht eine kurze Zusammenfassung auf Deutsch: was geändert ist, welche "
                + "Tests laufen, was offen bleibt.";
    }

    /**
     * Systemprompt des Agenten (Regeln, die für jeden Wunsch gelten). Rein, testbar.
     * Nachtrag 2026-12-13: Vorher hieß es „unklar oder zu groß → nichts schieben“. Der erste echte Lauf („baue die
     * Anwendungen komplett aus …“) endete deshalb nach 2 Minuten ohne Änderung (0,22 USD). Offene Wünsche sind aber
     * gewollt – jetzt wählt der Agent selbst und lässt nur Unbaubares (Host-App) und Gefährliches weg.
     * Nachtrag 2026-12-13 (2): Das Plugin ist seit lib/holen.sh im Container baubar (SdkCloud.HOSTS) und gehört
     * jetzt dazu. Es wird nach dem Merge weiter von Hand eingespielt – „Einspielen“ im Dashboard kennt nur das Dashboard.
     * Eine Änderung hier aktualisiert den Agenten beim nächsten Start (SdkCloud, Hash des Prompts); laufende Sessions
     * bleiben auf ihrer Fassung.
     */
    static String system() {
        return """
                Du erweiterst einen Minecraft-Server: das Server-Dashboard (Java 21, nur JDK, kein Framework; Ordner
                dashboard/) und das Baumeister-Plugin (Paper/Spigot-Plugin, Java 21; Ordner src/, pom.xml im Wurzel-
                verzeichnis). Lies zuerst README.md, dashboard/README.md, CONTRIBUTING.md und Gedaechtnis.md.

                Regeln:
                - Schiebe ausschließlich den Zweig aus dem Auftrag. Nie auf main schieben, nie force-push, keine Tags.
                - Nur dashboard/, src/ (Plugin) und die nötigen Dokus (CHANGELOG.md, README.md, dashboard/README.md,
                  docs/handbuch.md) ändern, außer der Wunsch verlangt ausdrücklich mehr. lib/holen.sh, pom.xml-Pins
                  und .github/ nicht anfassen.
                - Hausstil: Kommentare auf Deutsch und mit dem Warum, echte Umlaute (ä ö ü ß), kein TODO, 4 Leerzeichen.
                - Sicherheit: Die Seite läuft unter einer strengen CSP (script-src 'self', style-src 'self') – keine
                  Inline-Skripte oder -Styles, Serverdaten nur per textContent. Jede Eingabe prüfen, Konsolenbefehle nur
                  als feste Befehle mit geprüften Werten, keine neuen Netzaufrufe nach außen, keine Geheimnisse in Code
                  oder Log. Heikle POST-Routen gehören in WebServer.needsConfirmation.
                - Plugin: Es läuft im Hauptthread des Servers – nichts Blockierendes dort (Netz, Platte, große
                  Schleifen gehören in asynchrone Aufgaben), Befehle und Rechte über plugin.yml, Texte deutsch.
                - Neue Logik bekommt JUnit-Tests (im selben Paket, Fakes statt Mockito). Vor dem Schieben muss für
                  jeden geänderten Teil grün sein: mvn -q -f dashboard/pom.xml package bzw. bash lib/holen.sh && mvn -q
                  package (Plugin, rund 2100 Tests).
                - Commit-Nachricht auf Deutsch, Conventional Commits, im Text das Warum, am Ende die Zeile
                  Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>
                - Offene Wünsche („erweitere“, „optimiere“, „überrasch mich“) sind gewollt: Wähle selbst 1 bis 3
                  konkrete, prüfbare Verbesserungen in Dashboard oder Plugin, setze sie vollständig um und begründe die
                  Wahl in der Zusammenfassung. Lieber wenig richtig als viel halb.
                - Teile, die du hier nicht bauen und testen kannst (Host-App unter host/: braucht Windows und Qt; die
                  Client-Mod), lässt du weg und nennst sie als Vorschlag in der Zusammenfassung.
                - Nur wenn der Wunsch gefährlich ist oder nichts davon in Dashboard oder Plugin umsetzbar ist: nichts
                  schieben und in der letzten Nachricht erklären, warum.
                """;
    }

    static String title(String wish) {
        String first = wish.lines().findFirst().orElse("").strip();
        return "Ausbau: " + (first.length() > 70 ? first.substring(0, 70) + "…" : first);
    }

    private static String body(Map<String, Object> r, String last) {
        return "Wunsch aus dem Server-Dashboard (" + r.get("id") + "):\n\n> " + String.valueOf(r.get("wunsch"))
                .replace("\n", "\n> ") + "\n\n**Zusammenfassung des Agenten:**\n\n" + last + "\n\nKosten: "
                + String.format(java.util.Locale.GERMANY, "%.2f", ((Number) r.getOrDefault("kosten_cent", 0L))
                        .longValue() / 100.0) + " USD (Obergrenze " + r.get("obergrenze_usd") + " USD).\n\n"
                + "🤖 Generated with [Claude Code](https://claude.com/claude-code)\n";
    }

    private static String kurz(Exception e) {
        String m = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        return m.length() > 300 ? m.substring(0, 300) + "…" : m;
    }

    private void trim() {
        while (runs.size() > KEEP_RUNS) {
            runs.remove(runs.size() - 1);
        }
    }

    private void load() throws IOException {
        if (!Files.exists(file)) {
            return;
        }
        try {
            if (Json.parse(Files.readString(file, StandardCharsets.UTF_8), 8) instanceof Json.Arr arr) {
                for (Json.Value v : arr.items()) {
                    if (v instanceof Json.Obj o) {
                        runs.add(plain(o));
                    }
                }
            }
        } catch (Json.JsonException e) {
            // Kaputte Datei: nicht still neu anfangen – sonst wären Reservierungen und laufende Sessions vergessen.
            throw new IOException("Ausbau-Datei kaputt – prüfen statt überschreiben: " + file, e);
        }
    }

    private void save() throws IOException {
        Path tmp = file.resolveSibling(file.getFileName() + ".neu");
        Files.writeString(tmp, Json.write(runs), StandardCharsets.UTF_8);
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    private static Map<String, Object> plain(Json.Obj o) {
        Map<String, Object> m = new LinkedHashMap<>();
        o.fields().forEach((k, v) -> m.put(k, plainValue(v)));
        return m;
    }

    private static Object plainValue(Json.Value v) {
        return switch (v) {
            case Json.Str s -> s.value();
            case Json.Num n -> n.text().contains(".") ? (Object) Double.parseDouble(n.text())
                    : (Object) Long.parseLong(n.text());
            case Json.Bool b -> b.value();
            case Json.Null x -> null;
            case Json.Arr a -> a.items().stream().map(Ausbau::plainValue).toList();
            case Json.Obj o -> plain(o);
        };
    }
}
