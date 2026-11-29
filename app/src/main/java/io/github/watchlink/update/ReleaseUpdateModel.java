package io.github.watchlink.update;

import io.github.watchlink.live.SimpleJson;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java release metadata parser, semantic version comparator, SHA256SUMS parser,
 * and China-mainland GitHub CDN endpoint builder for WatchLink's on-demand update checker.
 */
public final class ReleaseUpdateModel {
    public static final String GITHUB_OWNER = "maimaiguanfan";
    public static final String GITHUB_REPO = "WatchLink";
    public static final String REPO_URL = "https://github.com/" + GITHUB_OWNER + "/" + GITHUB_REPO;
    public static final String RELEASES_PAGE_URL = REPO_URL + "/releases";
    public static final String LATEST_API_URL =
            "https://api.github.com/repos/" + GITHUB_OWNER + "/" + GITHUB_REPO + "/releases/latest";
    public static final String LATEST_WEB_JSON_URL = REPO_URL + "/releases/latest";

    private static final String ALLOWED_DOWNLOAD_PREFIX = REPO_URL + "/releases/download/";
    private static final String ALLOWED_RELEASE_TAG_PREFIX = REPO_URL + "/releases/tag/";
    private static final Pattern VERSION_TOKEN = Pattern.compile("(\\d+(?:\\.\\d+)+)(?:-([A-Za-z0-9._-]+))?");
    private static final Pattern SHA256_LINE = Pattern.compile("^([0-9a-fA-F]{64})\\s+\\*?(.+)$");

    /** Verified Mainland-China-accessible CDN proxies supporting GitHub Releases API JSON. */
    public static final List<CdnMirror> API_CDN_MIRRORS = List.of(
            new CdnMirror("gh-proxy.com", "https://gh-proxy.com/"),
            new CdnMirror("hk.gh-proxy.com", "https://hk.gh-proxy.com/"),
            new CdnMirror("gh-proxy.org", "https://gh-proxy.org/"),
            new CdnMirror("v6.gh-proxy.org", "https://v6.gh-proxy.org/")
    );

    /** Verified Mainland-China-accessible CDN proxies supporting GitHub web /releases/latest JSON. */
    public static final List<CdnMirror> WEB_JSON_CDN_MIRRORS = List.of(
            new CdnMirror("ghfast.top", "https://ghfast.top/"),
            new CdnMirror("ghproxy.net", "https://ghproxy.net/")
    );

    /** Verified Mainland-China-accessible CDN proxies supporting GitHub Release APK downloads. */
    public static final List<CdnMirror> FILE_CDN_MIRRORS = List.of(
            new CdnMirror("ghfast.top", "https://ghfast.top/"),
            new CdnMirror("gh-proxy.com", "https://gh-proxy.com/"),
            new CdnMirror("hk.gh-proxy.com", "https://hk.gh-proxy.com/"),
            new CdnMirror("gh-proxy.org", "https://gh-proxy.org/"),
            new CdnMirror("ghproxy.net", "https://ghproxy.net/")
    );

    public record CdnMirror(String label, String prefix) {}

    public enum MetadataFormat {
        GITHUB_API,
        GITHUB_WEB_JSON
    }

    public record MetadataEndpoint(String label, String url, MetadataFormat format) {}

    public record DownloadCandidate(String label, String url) {}

    public record ReleaseInfo(
            String tagName,
            String versionName,
            String title,
            String notes,
            String htmlUrl,
            String apkName,
            String apkUrl,
            long apkSizeBytes,
            String sha256Url,
            String sourceLabel) {

        public ReleaseInfo withApkAsset(String newApkName, String newApkUrl, long newApkSizeBytes) {
            return new ReleaseInfo(
                    tagName, versionName, title, notes, htmlUrl,
                    newApkName, newApkUrl, newApkSizeBytes, sha256Url, sourceLabel);
        }
    }

    private ReleaseUpdateModel() {}

    /** Returns ordered metadata endpoints: Mainland China CDN mirrors first, direct GitHub fallback last. */
    public static List<MetadataEndpoint> buildMetadataEndpoints() {
        List<MetadataEndpoint> out = new ArrayList<>();
        for (CdnMirror mirror : API_CDN_MIRRORS) {
            out.add(new MetadataEndpoint(
                    mirror.label(),
                    mirror.prefix() + LATEST_API_URL,
                    MetadataFormat.GITHUB_API));
        }
        for (CdnMirror mirror : WEB_JSON_CDN_MIRRORS) {
            out.add(new MetadataEndpoint(
                    mirror.label(),
                    mirror.prefix() + LATEST_WEB_JSON_URL,
                    MetadataFormat.GITHUB_WEB_JSON));
        }
        out.add(new MetadataEndpoint("GitHub 直连", LATEST_API_URL, MetadataFormat.GITHUB_API));
        return List.copyOf(out);
    }

    /**
     * Returns ordered download candidates for a verified GitHub Release asset URL:
     * Mainland China CDN mirrors first, direct GitHub fallback last.
     */
    public static List<DownloadCandidate> buildDownloadCandidates(String rawAssetUrl) {
        if (!isTrustedReleaseAssetUrl(rawAssetUrl)) {
            return List.of();
        }
        List<DownloadCandidate> out = new ArrayList<>();
        for (CdnMirror mirror : FILE_CDN_MIRRORS) {
            out.add(new DownloadCandidate(mirror.label(), mirror.prefix() + rawAssetUrl));
        }
        out.add(new DownloadCandidate("GitHub 直连", rawAssetUrl));
        return List.copyOf(out);
    }

    /** Candidate APK filenames when release metadata came from lightweight web-JSON fallback. */
    public static List<String> fallbackApkNamesForTag(String tagName, String versionName) {
        List<String> names = new ArrayList<>();
        String ver = normalizeVersion(versionName);
        String tag = tagName == null ? "" : tagName.trim();
        if (!ver.isEmpty()) {
            names.add("WatchLink-" + ver + ".apk");
            names.add("WatchLink_" + ver + ".apk");
        }
        if (!tag.isEmpty() && !tag.equals(ver)) {
            names.add("WatchLink-" + tag + ".apk");
            names.add("WatchLink_" + tag + ".apk");
        }
        return List.copyOf(names);
    }

    public static String buildRawReleaseAssetUrl(String tagName, String fileName) {
        if (tagName == null || fileName == null) return "";
        String t = tagName.trim();
        String f = fileName.trim();
        if (t.isEmpty() || f.isEmpty() || t.contains("/") || t.contains("..") || f.contains("/") || f.contains("..")) {
            return "";
        }
        return ALLOWED_DOWNLOAD_PREFIX + t + "/" + f;
    }

    public static boolean isTrustedReleaseAssetUrl(String url) {
        if (url == null) return false;
        String trimmed = url.trim();
        if (!trimmed.startsWith(ALLOWED_DOWNLOAD_PREFIX)) return false;
        if (trimmed.contains("..") || trimmed.contains("\\") || trimmed.contains(" ")) return false;
        return trimmed.length() > ALLOWED_DOWNLOAD_PREFIX.length();
    }

    public static boolean isTrustedReleaseHtmlUrl(String url) {
        if (url == null) return false;
        String trimmed = url.trim();
        return trimmed.equals(RELEASES_PAGE_URL) || trimmed.startsWith(ALLOWED_RELEASE_TAG_PREFIX);
    }

    /** Parses GitHub Releases API JSON ({@code /repos/.../releases/latest}). */
    public static ReleaseInfo parseGitHubApiRelease(String json, String sourceLabel) {
        Map<String, Object> root = SimpleJson.parseObject(json);
        if (root == null) return null;
        if (Boolean.TRUE.equals(root.get("draft")) || Boolean.TRUE.equals(root.get("prerelease"))) {
            return null;
        }
        String tag = str(root.get("tag_name"));
        if (tag.isEmpty()) return null;
        String version = normalizeVersion(tag);
        if (version.isEmpty()) return null;

        String title = str(root.get("name"));
        if (title.isEmpty()) title = "WatchLink " + version;
        String body = sanitizeNotes(str(root.get("body")));
        String htmlUrl = str(root.get("html_url"));
        if (!isTrustedReleaseHtmlUrl(htmlUrl)) {
            htmlUrl = ALLOWED_RELEASE_TAG_PREFIX + tag;
        }

        String apkName = "";
        String apkUrl = "";
        long apkSize = -1L;
        String sha256Url = "";

        Object rawAssets = root.get("assets");
        if (rawAssets instanceof List<?> assets) {
            for (Object item : assets) {
                if (!(item instanceof Map<?, ?> asset)) continue;
                String name = str(asset.get("name"));
                String dlUrl = str(asset.get("browser_download_url"));
                long size = toLong(asset.get("size"), -1L);
                if (!isTrustedReleaseAssetUrl(dlUrl)) continue;
                String low = name.toLowerCase(Locale.US);
                if (low.endsWith(".apk")) {
                    boolean better = apkUrl.isEmpty()
                            || (low.startsWith("watchlink") && !apkName.toLowerCase(Locale.US).startsWith("watchlink"));
                    if (better) {
                        apkName = name;
                        apkUrl = dlUrl;
                        apkSize = size;
                    }
                } else if (low.equals("sha256sums") || low.equals("sha256sums.txt")) {
                    sha256Url = dlUrl;
                }
            }
        }

        return new ReleaseInfo(
                tag, version, title, body, htmlUrl,
                apkName, apkUrl, apkSize, sha256Url,
                sourceLabel == null ? "" : sourceLabel);
    }

    /**
     * Parses lightweight JSON from {@code https://github.com/owner/repo/releases/latest}
     * with {@code Accept: application/json} (supported by ghfast.top / ghproxy.net).
     */
    public static ReleaseInfo parseLatestWebJson(String json, String sourceLabel) {
        Map<String, Object> root = SimpleJson.parseObject(json);
        if (root == null) return null;
        String tag = str(root.get("tag_name"));
        if (tag.isEmpty()) return null;
        String version = normalizeVersion(tag);
        if (version.isEmpty()) return null;

        String defaultApkName = "WatchLink-" + version + ".apk";
        String defaultApkUrl = buildRawReleaseAssetUrl(tag, defaultApkName);
        String sha256Url = buildRawReleaseAssetUrl(tag, "SHA256SUMS");
        String htmlUrl = ALLOWED_RELEASE_TAG_PREFIX + tag;

        return new ReleaseInfo(
                tag, version, "WatchLink " + version, "", htmlUrl,
                defaultApkName, defaultApkUrl, -1L, sha256Url,
                sourceLabel == null ? "" : sourceLabel);
    }

    /** Extracts a 64-char lowercase SHA-256 hex digest for {@code expectedFilename} from SHA256SUMS text. */
    public static String parseSha256ForFile(String text, String expectedFilename) {
        if (text == null || text.isEmpty() || expectedFilename == null || expectedFilename.trim().isEmpty()) {
            return null;
        }
        String target = expectedFilename.trim();
        for (String rawLine : text.split("\\r?\\n")) {
            String line = rawLine.trim();
            if (line.isEmpty()) continue;
            Matcher m = SHA256_LINE.matcher(line);
            if (!m.matches()) continue;
            String digest = m.group(1).toLowerCase(Locale.US);
            String file = m.group(2).trim();
            int slash = file.lastIndexOf('/');
            String base = slash >= 0 ? file.substring(slash + 1) : file;
            if (file.equals(target) || base.equals(target)) {
                return digest;
            }
        }
        return null;
    }

    /** Normalizes tags like {@code v0.67.0}, {@code 0.67.0}, or {@code WatchLink_0.67.0} into {@code 0.67.0}. */
    public static String normalizeVersion(String raw) {
        if (raw == null) return "";
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return "";
        Matcher m = VERSION_TOKEN.matcher(trimmed);
        if (!m.find()) return "";
        String core = m.group(1);
        String pre = m.group(2);
        return (pre == null || pre.isEmpty()) ? core : (core + "-" + pre);
    }

    /**
     * Compares two normalized or raw semantic versions.
     * Returns &gt; 0 when {@code a} is newer than {@code b}, 0 when equal, &lt; 0 when older.
     */
    public static int compareVersions(String a, String b) {
        String na = normalizeVersion(a);
        String nb = normalizeVersion(b);
        if (na.equals(nb)) return 0;
        if (na.isEmpty()) return -1;
        if (nb.isEmpty()) return 1;

        int dashA = na.indexOf('-');
        int dashB = nb.indexOf('-');
        String coreA = dashA >= 0 ? na.substring(0, dashA) : na;
        String coreB = dashB >= 0 ? nb.substring(0, dashB) : nb;
        String preA = dashA >= 0 ? na.substring(dashA + 1) : "";
        String preB = dashB >= 0 ? nb.substring(dashB + 1) : "";

        String[] partsA = coreA.split("\\.");
        String[] partsB = coreB.split("\\.");
        int max = Math.max(partsA.length, partsB.length);
        for (int i = 0; i < max; i++) {
            int va = i < partsA.length ? parseIntSafe(partsA[i]) : 0;
            int vb = i < partsB.length ? parseIntSafe(partsB[i]) : 0;
            if (va != vb) return Integer.compare(va, vb);
        }
        if (preA.isEmpty() && preB.isEmpty()) return 0;
        if (preA.isEmpty()) return 1;
        if (preB.isEmpty()) return -1;
        return preA.compareToIgnoreCase(preB);
    }

    public static boolean isNewer(String remoteVersion, String currentVersion) {
        return compareVersions(remoteVersion, currentVersion) > 0;
    }

    public static String formatBytes(long bytes) {
        if (bytes < 0L) return "";
        if (bytes < 1024L) return bytes + " B";
        if (bytes < 1024L * 1024L) return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
        return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0));
    }

    private static String sanitizeNotes(String raw) {
        if (raw == null) return "";
        String normalized = raw.replace("\r\n", "\n").replace('\r', '\n').trim();
        if (normalized.length() > 1_200) {
            return normalized.substring(0, 1_200).trim() + "…";
        }
        return normalized;
    }

    private static String str(Object value) {
        return value instanceof String s ? s.trim() : "";
    }

    private static long toLong(Object value, long fallback) {
        if (value instanceof Number n) return n.longValue();
        return fallback;
    }

    private static int parseIntSafe(String part) {
        try {
            return Integer.parseInt(part);
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }
}
