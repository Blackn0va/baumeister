package com.blackn0va.baumeister.claude;

import com.anthropic.client.AnthropicClient;
import com.anthropic.models.beta.BetaCurrency;
import com.anthropic.models.beta.BetaMonetaryAmount;
import com.anthropic.models.beta.agents.AgentCreateParams;
import com.anthropic.models.beta.agents.AgentUpdateParams;
import com.anthropic.models.beta.agents.BetaManagedAgentsAgentToolset20260401Params;
import com.anthropic.models.beta.agents.BetaManagedAgentsAgentToolsetDefaultConfigParams;
import com.anthropic.models.beta.agents.BetaManagedAgentsAlwaysAllowPolicy;
import com.anthropic.models.beta.agents.BetaManagedAgentsModel;
import com.anthropic.models.beta.agents.BetaManagedAgentsModelConfigParams;
import com.anthropic.models.beta.agents.BetaManagedAgentsWebFetchToolConfigParams;
import com.anthropic.models.beta.agents.BetaManagedAgentsWebSearchToolConfigParams;
import com.anthropic.models.beta.environments.BetaCloudConfigParams;
import com.anthropic.models.beta.environments.BetaLimitedNetworkParams;
import com.anthropic.models.beta.environments.BetaPackagesParams;
import com.anthropic.models.beta.environments.EnvironmentCreateParams;
import com.anthropic.models.beta.environments.EnvironmentUpdateParams;
import com.anthropic.models.beta.sessions.BetaManagedAgentsAgentWithOverridesParams;
import com.anthropic.models.beta.sessions.BetaManagedAgentsGitHubRepositoryResourceParams;
import com.anthropic.models.beta.sessions.SessionCreateParams;
import com.anthropic.models.beta.sessions.events.BetaManagedAgentsSessionEvent;
import com.anthropic.models.beta.sessions.events.BetaManagedAgentsUserInterruptEventParams;
import com.anthropic.models.beta.sessions.events.BetaManagedAgentsUserMessageEventParams;
import com.anthropic.models.beta.sessions.events.EventListParams;
import com.anthropic.models.beta.sessions.events.EventSendParams;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.logging.Logger;

/**
 * Managed Agents über das Anthropic-SDK (Ausbau, 2026-12-13).
 *
 * Agent und Umgebung sind dauerhafte Objekte: einmal anlegen, Kennung merken (ausbau-ids.properties im Zustandsordner),
 * bei jedem Lauf nur eine neue Session. Ändert sich der Systemprompt (neue Fassung dieser Anbindung), wird der Agent
 * aktualisiert statt neu angelegt – Sessions hängen an seiner Fassung (Doku: „Agent ONCE, not every run“).
 *
 * Umgebung: Cloud-Container mit begrenztem Netz (nur Paketquellen: JDK und Maven per apt, Abhängigkeiten aus Maven
 * Central, dazu die Quellen von lib/holen.sh für das Plugin – siehe HOSTS). Werkzeuge: Bash, Dateien – ohne Websuche und Webabruf (ein Ausbau braucht das Repo, nicht das Netz).
 * Erlaubnis „always_allow“: Niemand sitzt daneben, der Rückfragen beantwortet; eine offene Rückfrage hielte die
 * Session an. Die Grenze ist der Container selbst – er sieht das GitHub-Zeichen nie.
 *
 * Threads: von Ausbau aus (synchronized). Fehler: Ausnahmen des SDK gehen an Ausbau.
 */
final class SdkCloud implements Ausbau.Cloud {

    static final String MODEL = "claude-opus-5-5";

    /**
     * Erlaubte Hosts im Container. Nachtrag 2026-12-13: Vorher nur Maven Central – das Plugin war im Container nicht
     * baubar, weil lib/holen.sh die Spigot-API (hub.spigotmc.org), WorldEdit/CoreProtect (cdn.modrinth.com) und die
     * Voicechat-API (maven.maxhenkel.de) holt und Maven PacketEvents aus repo.codemc.io lädt. Jede Datei ist dort per
     * SHA-256 bzw. SHA-1 gepinnt (holen.sh, checksumPolicy fail). Ändert sich die Liste, wird die bestehende Umgebung
     * beim nächsten Start aktualisiert (Schlüssel „hosts“ in ausbau-ids.properties).
     */
    static final List<String> HOSTS = List.of("repo.maven.apache.org", "repo1.maven.org", "hub.spigotmc.org",
            "cdn.modrinth.com", "maven.maxhenkel.de", "repo.codemc.io");
    private static final Logger LOG = Logger.getLogger("claude");

    private final AnthropicClient client;
    private final Path ids;
    private final String repoUrl;
    private final String token;

    SdkCloud(AnthropicClient client, Path ids, String repo, String githubToken) {
        this.client = client;
        this.ids = ids;
        this.repoUrl = "https://github.com/" + repo;
        this.token = githubToken;
    }

    @Override
    public String start(String title, String prompt, String branch, long budgetCents, String model, String effort)
            throws IOException {
        Properties p = ensure();
        // Modell je Session überschreiben statt je Modell einen eigenen Agenten (2026-12-16): Der Agent bleibt einer,
        // Systemprompt und Werkzeuge bleiben gleich. Die Überschreibung ersetzt das Modell-Objekt ganz – deshalb den
        // Aufwand immer mitgeben, sonst liefe die Session mit der Vorgabe des Modells statt mit dem gewählten.
        var session = client.beta().sessions().create(SessionCreateParams.builder()
                .agent(BetaManagedAgentsAgentWithOverridesParams.builder()
                        .id(p.getProperty("agent"))
                        .model(BetaManagedAgentsModelConfigParams.builder()
                                .id(model)
                                .effort(BetaManagedAgentsModelConfigParams.Effort.BetaManagedAgentsEffortLevel.of(effort))
                                .build())
                        .build())
                .environmentId(p.getProperty("umgebung"))
                .title(title)
                .addResource(BetaManagedAgentsGitHubRepositoryResourceParams.builder()
                        .url(repoUrl)
                        .authorizationToken(token)
                        .branchCheckout("main")
                        .build())
                .limitBudget(BetaMonetaryAmount.builder().amount(Long.toString(budgetCents)).currency(BetaCurrency.USD)
                        .build())
                .addInitialEvent(BetaManagedAgentsUserMessageEventParams.builder().addTextContent(prompt).build())
                .build());
        LOG.info("claude | ausbau_session | id=" + session.id() + " modell=" + model + " aufwand=" + effort);
        return session.id();
    }

    @Override
    public Ausbau.Info info(String sessionId) {
        var s = client.beta().sessions().retrieve(sessionId);
        long cents = s.usage().listCost().map(c -> parseCents(c.amount())).orElse(0L);
        String stop = "";
        List<String> texts = new ArrayList<>();
        // Neueste zuerst, eine Seite genügt: Gebraucht werden der letzte Stillstand und die letzten Nachrichten.
        var page = client.beta().sessions().events().list(sessionId, EventListParams.builder()
                .order(EventListParams.Order.DESC).limit(100).build());
        for (BetaManagedAgentsSessionEvent e : page.data()) {
            Map<?, ?> m = e._json().map(j -> j.convert(Map.class)).orElse(Map.of());
            if (stop.isEmpty() && e.isSessionStatusIdle() && m.get("stop_reason") instanceof Map<?, ?> r
                    && r.get("type") instanceof String t) {
                stop = t;
            }
            if (e.isAgentMessage() && texts.size() < 5 && m.get("content") instanceof List<?> blocks) {
                StringBuilder b = new StringBuilder();
                for (Object o : blocks) {
                    if (o instanceof Map<?, ?> blk && blk.get("text") instanceof String t) {
                        b.append(t);
                    }
                }
                if (!b.isEmpty()) {
                    texts.add(b.length() > 4000 ? b.substring(0, 4000) + "…" : b.toString());
                }
            }
        }
        Collections.reverse(texts);
        return new Ausbau.Info(s.status().toString().toLowerCase(java.util.Locale.ROOT), stop, cents, texts);
    }

    @Override
    public void interrupt(String sessionId) {
        client.beta().sessions().events().send(sessionId, EventSendParams.builder()
                .addEvent(BetaManagedAgentsUserInterruptEventParams.builder().build()).build());
    }

    /** "1234" (Cent als Ganzzahl-Text) → 1234; Unlesbares zählt als 0 und steht im Log. */
    static long parseCents(String amount) {
        try {
            return Long.parseLong(amount);
        } catch (NumberFormatException e) {
            LOG.warning("claude | ausbau_kosten_unlesbar | wert=" + amount);
            return 0;
        }
    }

    /** Agent und Umgebung einmalig anlegen bzw. den Agenten auf den aktuellen Systemprompt bringen. */
    private synchronized Properties ensure() throws IOException {
        Properties p = new Properties();
        if (Files.exists(ids)) {
            try (Reader r = Files.newBufferedReader(ids, StandardCharsets.UTF_8)) {
                p.load(r);
            }
        }
        boolean changed = false;
        if (p.getProperty("umgebung") == null) {
            var env = client.beta().environments().create(EnvironmentCreateParams.builder()
                    .name("baumeister-ausbau")
                    .config(config())
                    .build());
            p.setProperty("umgebung", env.id());
            p.setProperty("hosts", String.join(",", HOSTS));
            changed = true;
            LOG.info("claude | ausbau_umgebung_angelegt | id=" + env.id());
        } else if (!String.join(",", HOSTS).equals(p.getProperty("hosts"))) {
            client.beta().environments().update(p.getProperty("umgebung"),
                    EnvironmentUpdateParams.builder().config(config()).build());
            p.setProperty("hosts", String.join(",", HOSTS));
            changed = true;
            LOG.info("claude | ausbau_umgebung_aktualisiert | id=" + p.getProperty("umgebung") + " hosts=" + HOSTS.size());
        }
        String system = Ausbau.system();
        String hash = Integer.toHexString(system.hashCode());
        if (p.getProperty("agent") == null) {
            var agent = client.beta().agents().create(AgentCreateParams.builder()
                    .name("Baumeister-Ausbau")
                    .description("Erweitert das Server-Dashboard nach Wünschen aus dem Dashboard; schiebt nur Zweige.")
                    .model(BetaManagedAgentsModel.of(MODEL))
                    .system(system)
                    .addTool(toolset())
                    .build());
            p.setProperty("agent", agent.id());
            p.setProperty("prompt", hash);
            changed = true;
            LOG.info("claude | ausbau_agent_angelegt | id=" + agent.id());
        } else if (!hash.equals(p.getProperty("prompt"))) {
            client.beta().agents().update(p.getProperty("agent"), AgentUpdateParams.builder().system(system).build());
            p.setProperty("prompt", hash);
            changed = true;
            LOG.info("claude | ausbau_agent_aktualisiert | id=" + p.getProperty("agent"));
        }
        if (changed) {
            Path tmp = ids.resolveSibling(ids.getFileName() + ".neu");
            try (Writer w = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                p.store(w, "Ausbau: Kennungen von Agent und Umgebung (nicht von Hand ändern)");
            }
            Files.move(tmp, ids, java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        }
        return p;
    }

    private static BetaCloudConfigParams config() {
        // Maven Central ausdrücklich: ob „Paketquellen“ ihn einschließen, ist nicht belegt.
        var net = BetaLimitedNetworkParams.builder().allowPackageManagers(true);
        HOSTS.forEach(net::addAllowedHost);
        return BetaCloudConfigParams.builder()
                .networking(net.build())
                .packages(BetaPackagesParams.builder().addApt("openjdk-21-jdk-headless").addApt("maven").build())
                .build();
    }

    private static BetaManagedAgentsAgentToolset20260401Params toolset() {
        return BetaManagedAgentsAgentToolset20260401Params.builder()
                .defaultConfig(BetaManagedAgentsAgentToolsetDefaultConfigParams.builder()
                        .permissionPolicy(BetaManagedAgentsAlwaysAllowPolicy.builder().build())
                        .build())
                .addConfig(BetaManagedAgentsWebFetchToolConfigParams.builder().enabled(false).build())
                .addConfig(BetaManagedAgentsWebSearchToolConfigParams.builder().enabled(false).build())
                .build();
    }
}
