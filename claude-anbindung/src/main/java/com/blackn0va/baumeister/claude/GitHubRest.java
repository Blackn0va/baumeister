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
