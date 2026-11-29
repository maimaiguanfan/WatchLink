package io.github.watchlink.update;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.List;
import org.junit.Test;

public class ReleaseUpdateModelTest {

    @Test
    public void comparesSemanticVersionsAndTagsCorrectly() {
        assertEquals("0.67.0", ReleaseUpdateModel.normalizeVersion("v0.67.0"));
        assertEquals("0.67.0", ReleaseUpdateModel.normalizeVersion("WatchLink_0.67.0"));
        assertEquals("0.68.0-rc1", ReleaseUpdateModel.normalizeVersion("v0.68.0-rc1"));

        assertTrue(ReleaseUpdateModel.isNewer("0.68.0", "0.67.0"));
        assertTrue(ReleaseUpdateModel.isNewer("v0.100.0", "0.67.0"));
        assertTrue(ReleaseUpdateModel.isNewer("1.0.0", "0.99.9"));
        assertTrue(ReleaseUpdateModel.isNewer("0.68.0", "0.68.0-rc1"));
        assertFalse(ReleaseUpdateModel.isNewer("0.67.0", "0.67.0"));
        assertFalse(ReleaseUpdateModel.isNewer("0.57.0", "0.67.0"));
        assertFalse(ReleaseUpdateModel.isNewer("0.68.0-rc1", "0.68.0"));
    }

    @Test
    public void parsesGitHubApiReleaseAndFiltersTrustedAssetUrls() {
        String apiJson = """
                {
                  "tag_name": "v0.68.0",
                  "name": "WatchLink 0.68.0",
                  "draft": false,
                  "prerelease": false,
                  "html_url": "https://github.com/maimaiguanfan/WatchLink/releases/tag/v0.68.0",
                  "body": "修复若干问题\\r\\n新增在线更新",
                  "assets": [
                    {
                      "name": "SHA256SUMS",
                      "size": 87,
                      "browser_download_url": "https://github.com/maimaiguanfan/WatchLink/releases/download/v0.68.0/SHA256SUMS"
                    },
                    {
                      "name": "WatchLink-0.68.0.apk",
                      "size": 9012345,
                      "browser_download_url": "https://github.com/maimaiguanfan/WatchLink/releases/download/v0.68.0/WatchLink-0.68.0.apk"
                    },
                    {
                      "name": "evil.apk",
                      "size": 123,
                      "browser_download_url": "https://evil.example.com/evil.apk"
                    }
                  ]
                }
                """;
        ReleaseUpdateModel.ReleaseInfo info = ReleaseUpdateModel.parseGitHubApiRelease(apiJson, "gh-proxy.com");
        assertNotNull(info);
        assertEquals("v0.68.0", info.tagName());
        assertEquals("0.68.0", info.versionName());
        assertEquals("WatchLink 0.68.0", info.title());
        assertEquals("修复若干问题\n新增在线更新", info.notes());
        assertEquals("WatchLink-0.68.0.apk", info.apkName());
        assertEquals("https://github.com/maimaiguanfan/WatchLink/releases/download/v0.68.0/WatchLink-0.68.0.apk", info.apkUrl());
        assertEquals(9012345L, info.apkSizeBytes());
        assertEquals("https://github.com/maimaiguanfan/WatchLink/releases/download/v0.68.0/SHA256SUMS", info.sha256Url());
        assertEquals("gh-proxy.com", info.sourceLabel());
    }

    @Test
    public void parsesWebJsonFallbackAndSha256Sums() {
        String webJson = "{\"id\":460013412,\"tag_name\":\"0.68.0\",\"update_url\":\"/maimaiguanfan/WatchLink/releases/tag/0.68.0\"}";
        ReleaseUpdateModel.ReleaseInfo info = ReleaseUpdateModel.parseLatestWebJson(webJson, "ghfast.top");
        assertNotNull(info);
        assertEquals("0.68.0", info.tagName());
        assertEquals("0.68.0", info.versionName());
        assertEquals("WatchLink-0.68.0.apk", info.apkName());
        assertEquals("https://github.com/maimaiguanfan/WatchLink/releases/download/0.68.0/WatchLink-0.68.0.apk", info.apkUrl());

        String sums = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef  WatchLink-0.68.0.apk\n";
        assertEquals(
                "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
                ReleaseUpdateModel.parseSha256ForFile(sums, "WatchLink-0.68.0.apk"));
        assertNull(ReleaseUpdateModel.parseSha256ForFile(sums, "Other.apk"));
    }

    @Test
    public void buildsCdnEndpointsFirstWithDirectGitHubFallbackAndRejectsUntrustedUrls() {
        List<ReleaseUpdateModel.MetadataEndpoint> meta = ReleaseUpdateModel.buildMetadataEndpoints();
        assertTrue(meta.size() >= 6);
        assertTrue(meta.get(0).url().startsWith("https://gh-proxy.com/"));
        assertEquals(ReleaseUpdateModel.LATEST_API_URL, meta.get(meta.size() - 1).url());

        String rawApk = "https://github.com/maimaiguanfan/WatchLink/releases/download/0.68.0/WatchLink-0.68.0.apk";
        List<ReleaseUpdateModel.DownloadCandidate> downloads = ReleaseUpdateModel.buildDownloadCandidates(rawApk);
        assertTrue(downloads.size() >= 5);
        assertTrue(downloads.get(0).url().startsWith("https://ghfast.top/https://github.com/"));
        assertEquals(rawApk, downloads.get(downloads.size() - 1).url());

        assertTrue(ReleaseUpdateModel.buildDownloadCandidates("https://evil.example.com/WatchLink.apk").isEmpty());
        assertTrue(ReleaseUpdateModel.buildDownloadCandidates("https://github.com/maimaiguanfan/WatchLink/releases/download/../x.apk").isEmpty());
    }
}
