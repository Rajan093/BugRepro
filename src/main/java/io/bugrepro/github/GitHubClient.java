package io.bugrepro.github;

import com.fasterxml.jackson.databind.JsonNode;
import io.bugrepro.util.Json;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Public GitHub repos and issues through the REST API (no login needed; 60 requests/hour unauthenticated). */
public final class GitHubClient {

    public record RepoRef(String owner, String name) {
        public String cloneUrl() { return "https://github.com/" + owner + "/" + name + ".git"; }
        public String slug() { return owner + "/" + name; }
    }

    private static final Pattern REPO = Pattern.compile("^https?://github\\.com/([\\w.-]+)/([\\w.-]+?)(?:\\.git)?(?:/.*)?$");
    private static final Pattern ISSUE = Pattern.compile("^https?://github\\.com/([\\w.-]+)/([\\w.-]+)/(?:issues|pull)/(\\d+).*$");
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15))
            .followRedirects(HttpClient.Redirect.NORMAL).build();

    public static RepoRef parseRepo(String url) {
        Matcher m = REPO.matcher(url.trim());
        if (!m.matches()) throw new IllegalArgumentException("not a GitHub repo URL: " + url);
        return new RepoRef(m.group(1), m.group(2));
    }

    public static boolean isIssueUrl(String s) {
        return s != null && ISSUE.matcher(s.trim()).matches();
    }

    public Issue fetchIssue(String issueUrl) {
        Matcher m = ISSUE.matcher(issueUrl.trim());
        if (!m.matches()) throw new IllegalArgumentException("not a GitHub issue URL: " + issueUrl);
        JsonNode n = get("https://api.github.com/repos/" + m.group(1) + "/" + m.group(2) + "/issues/" + m.group(3));
        return new Issue(n.path("title").asText(""), n.path("body").asText(""), issueUrl.trim());
    }

    public Issue fetchIssue(RepoRef repo, int number) {
        return fetchIssue("https://github.com/" + repo.slug() + "/issues/" + number);
    }

    public static JsonNode get(String url) {
        HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(30))
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "bugrepro");
        String token = System.getenv("GITHUB_TOKEN");
        if (token != null && !token.isBlank()) req.header("Authorization", "Bearer " + token);
        try {
            HttpResponse<String> resp = HTTP.send(req.GET().build(), HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() == 403 || resp.statusCode() == 429) {
                throw new IllegalStateException("GitHub rate limit reached (60 requests/hour without a token); try again later");
            }
            if (resp.statusCode() >= 400) throw new IllegalStateException("GitHub returned HTTP " + resp.statusCode() + " for " + url);
            return Json.MAPPER.readTree(resp.body());
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("could not reach GitHub: " + e.getMessage());
        }
    }
}
