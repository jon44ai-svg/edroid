package com.jon.edroid.net;

import com.jon.edroid.json.Json;
import com.jon.edroid.model.Github;
import java.io.IOException;
import java.net.URLEncoder;
import java.util.*;

/** Unauthenticated GitHub REST client (public repos/releases only). */
public class GithubClient {
    private static final String API = "https://api.github.com";

    public List<Github.Repo> listRepos(String user) throws IOException {
        String url = API + "/users/" + enc(user) + "/repos?per_page=100&sort=pushed";
        List<Github.Repo> out = new ArrayList<Github.Repo>();
        for (Object o : Json.asList(Json.parse(Http.getString(url)))) {
            Map<String, Object> m = Json.asMap(o);
            Github.Repo r = new Github.Repo();
            r.name = Json.asString(m.get("name"));
            r.fullName = Json.asString(m.get("full_name"));
            r.description = Json.asString(m.get("description"));
            r.language = Json.asString(m.get("language"));
            r.cloneUrl = Json.asString(m.get("clone_url"));
            r.pushedAt = Json.asString(m.get("pushed_at"));
            r.fork = Boolean.TRUE.equals(m.get("fork"));
            out.add(r);
        }
        return out;
    }

    public List<Github.Release> listReleases(String owner, String repo) throws IOException {
        String url = API + "/repos/" + enc(owner) + "/" + enc(repo) + "/releases?per_page=30";
        List<Github.Release> out = new ArrayList<Github.Release>();
        for (Object o : Json.asList(Json.parse(Http.getString(url))))
            out.add(parseRelease(Json.asMap(o)));
        return out;
    }

    /** Latest release, or null if the repo has none / does not exist yet. */
    public Github.Release latestRelease(String owner, String repo) throws IOException {
        String url = API + "/repos/" + enc(owner) + "/" + enc(repo) + "/releases/latest";
        try {
            return parseRelease(Json.asMap(Json.parse(Http.getString(url))));
        } catch (Http.HttpError e) {
            if (e.code == 404) return null;
            throw e;
        }
    }

    /** Newest release whose tag starts with tagPrefix and which carries
     *  assetName (exact), skipping prereleases. R30: eDroid manager
     *  (vX.Y.Z / edroid.apk) and eDroid Logger (logger-vX.Y.Z /
     *  edroid-logger.apk) release from the same repo on independent
     *  cadences — neither may masquerade as the other's update.
     *  Pure selection over an already-fetched list; JVM-testable. */
    public static Github.Release pickRelease(List<Github.Release> releases,
                                             String tagPrefix, String assetName) {
        Github.Release best = null;
        for (Github.Release rel : releases) {
            if (rel.prerelease || rel.tag == null
                    || !rel.tag.startsWith(tagPrefix)) continue;
            boolean hasAsset = assetName == null || assetName.isEmpty();
            for (Github.Asset a : rel.assets)
                if (a.name.equals(assetName)) hasAsset = true;
            if (!hasAsset) continue;
            if (best == null || com.jon.edroid.model.VersionCmp
                    .compare(rel.tag, best.tag) > 0) best = rel;
        }
        return best;
    }

    public Github.Release latestReleaseFor(String owner, String repo,
                                           String tagPrefix, String assetName)
            throws IOException {
        return pickRelease(listReleases(owner, repo), tagPrefix, assetName);
    }

    static Github.Release parseRelease(Map<String, Object> m) {
        Github.Release rel = new Github.Release();
        rel.tag = Json.asString(m.get("tag_name"));
        rel.name = Json.asString(m.get("name"));
        rel.publishedAt = Json.asString(m.get("published_at"));
        rel.htmlUrl = Json.asString(m.get("html_url"));
        rel.prerelease = Boolean.TRUE.equals(m.get("prerelease"));
        for (Object o : Json.asList(m.get("assets"))) {
            Map<String, Object> am = Json.asMap(o);
            Github.Asset a = new Github.Asset();
            a.name = Json.asString(am.get("name"));
            a.size = Json.asLong(am.get("size"));
            a.downloadUrl = Json.asString(am.get("browser_download_url"));
            rel.assets.add(a);
        }
        return rel;
    }

    private static String enc(String s) throws IOException {
        return URLEncoder.encode(s.trim(), "UTF-8").replace("+", "%20");
    }
}
