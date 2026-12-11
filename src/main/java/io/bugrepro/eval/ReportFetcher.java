package io.bugrepro.eval;

import com.fasterxml.jackson.databind.JsonNode;
import io.bugrepro.github.GitHubClient;
import io.bugrepro.github.Issue;
import io.bugrepro.util.Json;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

/** Fetches a Defects4J bug report once (Apache JIRA or GitHub) and caches it in eval/reports/. */
public final class ReportFetcher {

    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(20))
            .followRedirects(HttpClient.Redirect.NORMAL).build();

    private final Path cacheDir;

    public ReportFetcher(Path cacheDir) {
        this.cacheDir = cacheDir;
    }

    public Issue fetch(String bugId, String reportUrl) {
        Path f = cacheDir.resolve(bugId + ".json");
        try {
            if (Files.exists(f)) return Json.read(Files.readString(f), Issue.class);
        } catch (Exception ignored) {
            // refetch
        }
        Issue issue;
        if (reportUrl.contains("issues.apache.org/jira/browse/")) {
            String key = reportUrl.substring(reportUrl.lastIndexOf('/') + 1);
            JsonNode n = getJson("https://issues.apache.org/jira/rest/api/2/issue/" + key + "?fields=summary,description");
            issue = new Issue(n.path("fields").path("summary").asText(""), n.path("fields").path("description").asText(""), reportUrl);
        } else if (GitHubClient.isIssueUrl(reportUrl)) {
            issue = new GitHubClient().fetchIssue(reportUrl);
        } else {
            throw new IllegalStateException("unsupported report URL: " + reportUrl);
        }
        try {
            Files.createDirectories(cacheDir);
            Files.writeString(f, Json.write(issue));
        } catch (Exception ignored) {
            // cache is best effort
        }
        return issue;
    }

    private static JsonNode getJson(String url) {
        IllegalStateException last = null;
        for (int i = 0; i < 4; i++) {
            try {
                return getJsonOnce(url);
            } catch (IllegalStateException e) {
                last = e;
                try {
                    Thread.sleep(3000L * (i + 1));
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        throw last;
    }

    private static JsonNode getJsonOnce(String url) {
        try {
            HttpResponse<String> r = HTTP.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(30))
                    .header("Accept", "application/json").header("User-Agent", "bugrepro").GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            if (r.statusCode() >= 400) throw new IllegalStateException("HTTP " + r.statusCode() + " from " + url);
            return Json.MAPPER.readTree(r.body());
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("could not fetch " + url + ": " + e.getMessage());
        }
    }
}
