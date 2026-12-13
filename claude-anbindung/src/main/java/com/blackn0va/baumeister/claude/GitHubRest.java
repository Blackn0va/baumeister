package com.blackn0va.baumeister.claude;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;

/**
 * GitHub-REST für den Ausbau (2026-12-13): Stand von main, ob ein Zweig existiert, Pull Request anlegen.
 *
 * Nur feste Pfade unter /repos/&lt;repo&gt;/…, das Repo ist beim Start geprüft (Ausbau.REPO). HTTP wie im Hausstil:
 * java.net.http, keine Weiterleitungen (ein Redirect könnte das Zeichen an einen anderen Host tragen – OWASP A10),
 * HTTP/1.1, feste Zeitgrenzen. Das Zeichen steht nie im Log.
 *
 * Threads: zustandslos bis auf den threadsicheren HttpClient. Fehler: IOException mit Status und gekürzter Antwort.
 */
final class GitHubRest implements Ausbau.Git {

    private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
            .followRedirects(HttpClient.Redirect.NEVER).connectTimeout(Duration.ofSeconds(10)).build();
    private final URI base;
    private final String repo;
    private final String token;

    GitHubRest(String repo, String token) {
        this(URI.create("https://api.github.com"), repo, token);
    }

    /** base: im Test ein lokaler Fake-Server. */
    GitHubRest(URI base, String repo, String token) {
        if (!Ausbau.REPO.matcher(repo).matches()) {
            throw new IllegalArgumentException("Ungültiges Repo: " + repo);
        }
        this.base = base;
        this.repo = repo;
        this.token = token;
    }

    @Override
    public String headSha(String branch) throws Exception {
        HttpResponse<String> r = send("GET", "/repos/" + repo + "/git/ref/heads/" + branch, null);
        check(r, 200);
        if (Json.parse(r.body(), 8) instanceof Json.Obj o && o.get("object") instanceof Json.Obj obj
                && obj.get("sha") instanceof Json.Str s) {
            return s.value();
        }
        throw new IOException("GitHub: Antwort ohne sha");
    }

    @Override
    public boolean branchExists(String branch) throws Exception {
        HttpResponse<String> r = send("GET", "/repos/" + repo + "/branches/"
                + URLEncoder.encode(branch, StandardCharsets.UTF_8), null);
        if (r.statusCode() == 404) {
            return false;
        }
        check(r, 200);
        return true;
    }

    @Override
    public String pullRequest(String branch, String title, String body) throws Exception {
        HttpResponse<String> r = send("POST", "/repos/" + repo + "/pulls",
                Json.write(Map.of("title", title, "head", branch, "base", "main", "body", body)));
        if (r.statusCode() == 422) {
            // Gibt es schon (zweiter Abruf nach einem Neustart der Anbindung): den vorhandenen suchen.
            String owner = repo.substring(0, repo.indexOf('/'));
            HttpResponse<String> l = send("GET", "/repos/" + repo + "/pulls?state=all&head="
                    + URLEncoder.encode(owner + ":" + branch, StandardCharsets.UTF_8), null);
            check(l, 200);
            if (Json.parse(l.body(), 8) instanceof Json.Arr a && !a.items().isEmpty()
                    && a.items().get(0) instanceof Json.Obj o && o.get("html_url") instanceof Json.Str u) {
                return u.value();
            }
            throw new IOException("GitHub 422 und kein vorhandener Pull Request: " + cut(r.body()));
        }
        check(r, 201);
        if (Json.parse(r.body(), 8) instanceof Json.Obj o && o.get("html_url") instanceof Json.Str u) {
            return u.value();
        }
        throw new IOException("GitHub: Antwort ohne html_url");
    }

    @Override
    public Ausbau.PullState pullState(int number) throws Exception {
        HttpResponse<String> r = send("GET", "/repos/" + repo + "/pulls/" + number, null);
        check(r, 200);
        if (!(Json.parse(r.body(), 10) instanceof Json.Obj o) || !(o.get("head") instanceof Json.Obj head)) {
            throw new IOException("GitHub: Pull Request unlesbar");
        }
        Boolean mergeable = o.get("mergeable") instanceof Json.Bool b ? b.value() : null;
        return new Ausbau.PullState(str(o.get("state")), o.get("merged") instanceof Json.Bool m && m.value(),
                mergeable, str(head.get("ref")), str(head.get("sha")), str(o.get("title")));
    }

    @Override
    public java.util.List<String> checkConclusions(String sha) throws Exception {
        if (!sha.matches("[0-9a-f]{40}")) {
            throw new IOException("Ungültiger Commit");
        }
        HttpResponse<String> r = send("GET", "/repos/" + repo + "/commits/" + sha + "/check-runs?per_page=100", null);
        check(r, 200);
        java.util.List<String> out = new java.util.ArrayList<>();
        if (Json.parse(r.body(), 10) instanceof Json.Obj o && o.get("check_runs") instanceof Json.Arr runs) {
            for (Json.Value v : runs.items()) {
                if (v instanceof Json.Obj c) {
                    out.add("completed".equals(str(c.get("status"))) ? str(c.get("conclusion")) : null);
                }
            }
        }
        return out;
    }

    @Override
    public String merge(int number, String sha, String title) throws Exception {
        HttpResponse<String> r = send("PUT", "/repos/" + repo + "/pulls/" + number + "/merge",
                Json.write(Map.of("merge_method", "squash", "sha", sha, "commit_title", title)));
        if (r.statusCode() == 405 || r.statusCode() == 409) {
            // 405: Regeln von main verbieten den Merge (z. B. fehlendes Review), 409: Kopf hat sich geändert.
            throw new IOException("Merge abgelehnt (" + r.statusCode() + "): " + cut(r.body()));
        }
        check(r, 200);
        if (Json.parse(r.body(), 6) instanceof Json.Obj o && o.get("sha") instanceof Json.Str s) {
            return s.value();
        }
        throw new IOException("GitHub: Merge ohne Commit");
    }

    /** Host, auf den GitHub Artefakt-Downloads umleitet (gemessen 2026-12-13: productionresultssa15.blob.…). */
    static final java.util.regex.Pattern BLOB = java.util.regex.Pattern.compile("[a-z0-9]{3,63}\\.blob\\.core\\.windows\\.net");
    static final int MAX_ZIP = 40 * 1024 * 1024;

    @Override
    public java.util.Optional<Ausbau.Build> latestBuild(Ausbau.Art art) throws Exception {
        HttpResponse<String> r = send("GET", "/repos/" + repo + "/actions/workflows/" + art.workflow
                + "/runs?branch=main&status=success&event=push&per_page=1", null);
        check(r, 200);
        if (!(Json.parse(r.body(), 10) instanceof Json.Obj o) || !(o.get("workflow_runs") instanceof Json.Arr runs)
                || runs.items().isEmpty() || !(runs.items().get(0) instanceof Json.Obj run)) {
            return java.util.Optional.empty();
        }
        long id = num(run.get("id"));
        String sha = str(run.get("head_sha"));
        String message = run.get("head_commit") instanceof Json.Obj c ? str(c.get("message")) : "";
        HttpResponse<String> a = send("GET", "/repos/" + repo + "/actions/runs/" + id + "/artifacts", null);
        check(a, 200);
        if (Json.parse(a.body(), 10) instanceof Json.Obj ao && ao.get("artifacts") instanceof Json.Arr list) {
            for (Json.Value v : list.items()) {
                if (v instanceof Json.Obj a2 && (art.prefix + sha).equals(str(a2.get("name")))
                        && !(a2.get("expired") instanceof Json.Bool ex && ex.value())) {
                    return java.util.Optional.of(new Ausbau.Build(id, sha, message.lines().findFirst().orElse(""),
                            str(run.get("updated_at")), num(a2.get("id")), num(a2.get("size_in_bytes")),
                            str(a2.get("digest"))));
                }
            }
        }
        return java.util.Optional.empty();
    }

    @Override
    public byte[] artifactZip(Ausbau.Art art, long artifactId) throws Exception {
        HttpResponse<String> meta = send("GET", "/repos/" + repo + "/actions/artifacts/" + artifactId, null);
        check(meta, 200);
        if (!(Json.parse(meta.body(), 10) instanceof Json.Obj o)) {
            throw new IOException("GitHub: Artefakt unlesbar");
        }
        String name = str(o.get("name"));
        String digest = str(o.get("digest"));
        if (!name.startsWith(art.prefix) || o.get("expired") instanceof Json.Bool ex && ex.value()
                || !(o.get("workflow_run") instanceof Json.Obj wr) || !"main".equals(str(wr.get("head_branch")))
                || !digest.matches("sha256:[0-9a-f]{64}")) {
            // Nur Artefakte der verlangten Art aus Läufen auf main – ein Lauf aus einem Pull-Request-Zweig käme hier nicht durch.
            throw new IOException("Artefakt nicht von main oder ohne Prüfsumme: " + name);
        }
        HttpRequest req = HttpRequest.newBuilder(base.resolve("/repos/" + repo + "/actions/artifacts/" + artifactId
                + "/zip")).timeout(Duration.ofSeconds(30)).header("Authorization", "Bearer " + token)
                .header("Accept", "application/vnd.github+json").header("User-Agent", "baumeister-claude").GET().build();
        HttpResponse<byte[]> z = http.send(req, HttpResponse.BodyHandlers.ofByteArray());
        byte[] body;
        if (z.statusCode() == 302) {
            URI to = URI.create(z.headers().firstValue("Location").orElseThrow(() -> new IOException("302 ohne Ziel")));
            // Folgen nur zu GitHubs Ablage über https, OHNE Zeichen (die Adresse ist vorab signiert). Wer das Muster
            // lockert, schickt im schlimmsten Fall einen Download an einen fremden Host.
            if (!"https".equals(to.getScheme()) || to.getHost() == null || !BLOB.matcher(to.getHost()).matches()) {
                throw new IOException("Unerwartetes Download-Ziel: " + to.getHost());
            }
            HttpResponse<java.io.InputStream> d = http.send(HttpRequest.newBuilder(to).timeout(Duration.ofSeconds(60))
                    .GET().build(), HttpResponse.BodyHandlers.ofInputStream());
            try (java.io.InputStream in = d.body()) {
                if (d.statusCode() != 200) {
                    throw new IOException("Download " + d.statusCode());
                }
                body = in.readNBytes(MAX_ZIP + 1);
            }
        } else if (z.statusCode() == 200 && base.getHost() != null && base.getHost().equals("127.0.0.1")) {
            body = z.body(); // nur im Test: der Fake-Server liefert direkt
        } else {
            throw new IOException("GitHub " + z.statusCode());
        }
        if (body.length > MAX_ZIP) {
            throw new IOException("Artefakt zu groß");
        }
        if (!("sha256:" + Ausbau.sha256(body)).equals(digest)) {
            throw new IOException("Download passt nicht zur Prüfsumme von GitHub");
        }
        return body;
    }

    private static String str(Json.Value v) {
        return v instanceof Json.Str s ? s.value() : "";
    }

    private static long num(Json.Value v) {
        return v instanceof Json.Num n ? n.exactLong().orElse(-1L) : -1L;
    }

    private HttpResponse<String> send(String method, String path, String json) throws IOException,
            InterruptedException {
        HttpRequest.Builder b = HttpRequest.newBuilder(base.resolve(path)).timeout(Duration.ofSeconds(30))
                .header("Authorization", "Bearer " + token)
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .header("User-Agent", "baumeister-claude");
        b = json == null ? b.method(method, HttpRequest.BodyPublishers.noBody())
                : b.header("Content-Type", "application/json").method(method,
                        HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8));
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private static void check(HttpResponse<String> r, int expected) throws IOException {
        if (r.statusCode() != expected) {
            throw new IOException("GitHub " + r.statusCode() + ": " + cut(r.body()));
        }
    }

    private static String cut(String s) {
        return s == null ? "" : s.length() > 200 ? s.substring(0, 200) + "…" : s;
    }
}
