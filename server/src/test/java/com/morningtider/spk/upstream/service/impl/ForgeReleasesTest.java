package com.morningtider.spk.upstream.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.upstream.dto.ForgeOriginDto;
import com.morningtider.spk.upstream.dto.UpstreamAssetDto;
import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.mapper.GitForgeMapper;
import com.morningtider.spk.upstream.service.GitForgeCatalog;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javax.net.ssl.HttpsURLConnection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

/** 使用固定协议响应验证同源下载边界及 Git 提交绑定。 */
class ForgeReleasesTest {

    @Test
    void defaultBranchIsOnlyADirectReferenceUnderHeadsWithItsOwnPinnedCommit() {
        HttpsGitVersionLookup git = new HttpsGitVersionLookup();
        ReflectionTestUtils.setField(git,
            "allowedOrigins",
            "https://git.example");
        String repo = "https://git.example/team/demo";
        String sha = "3".repeat(40);
        String records = "ref: refs/heads/dev/trunk\tHEAD\n" + sha + "\tHEAD\n";
        assertEquals(new UpstreamCandidateDto("BRANCH", "dev/trunk", sha),
            git.parseHead(repo, records));
        assertNull(git.parseHead(repo, sha + "\tHEAD\n").commitSha());
        assertNull(git
                .parseHead(repo, records.replace("refs/heads/", "refs/tags/"))
                .commitSha());
        assertThrows(UpstreamException.class, () ->
            git.parseHead(repo, records.replace("trunk", "../title")));
        assertThrows(UpstreamException.class, () ->
            git.parseHead(repo, records.replace(sha, "not-a-commit")));
    }

    @Test
    void genericSingleRepositorySupportsMetadataTagsWithoutWideningOrigins() {
        HttpsGitVersionLookup git = new HttpsGitVersionLookup();
        ReflectionTestUtils.setField(git,
            "allowedOrigins",
            "https://git.example");
        GitForgeCatalog catalog = mock(GitForgeCatalog.class);
        ReflectionTestUtils.setField(git, "catalog", catalog);
        when(catalog.resolve("https://git.example")).thenReturn(new ForgeOriginDto("https://git.example", "GIT", 0));
        String tag = "v1.2.3+build.5";
        git.validate("https://git.example/demo.git", "TAG", tag);
        assertEquals(tag,
            HttpsGitVersionLookup.bestTag("5".repeat(40) + "\trefs/tags/" + tag + "\n",
                ""));
        for (String path : List.of("https://other.example/demo.git",
            "https://git.example/.git",
            "https://git.example/../demo")) {
            assertThrows(UpstreamException.class, () ->
                git.validate(path, "TAG", tag));
        }
        when(catalog.resolve("https://git.example")).thenReturn(new ForgeOriginDto("https://git.example", "GITLAB", 1));
        assertThrows(UpstreamException.class, () ->
            git.validate("https://git.example/demo.git", "TAG", tag));
    }

    @Test
    void releaseEndpointsRespectRepositoryAndNamespace() {
        assertEquals("https://git.example/api/v4/projects/team%2Fcore%2Ftool/releases?per_page=50&page=1",
            GitForge.GITLAB.releases("https://git.example/team/core/tool.git",
                1).toString());
        assertEquals("https://gitee.com/api/v5/repos/org/repo/releases?per_page=50&page=2",
            GitForge.GITEE.releases("https://gitee.com/org/repo", 2).toString());
        assertEquals("https://codeberg.org/api/v1/repos/other/proj/releases?limit=50&page=1",
            GitForge.FORGEJO.releases("https://codeberg.org/other/proj",
                1).toString());
        assertThrows(UpstreamException.class, () ->
            GitForge.GITEE.releases("https://gitee.com/a/b/c", 1));
    }

    @Test
    void latestStableTagIsPinnedAndIgnoresPrereleasesAndOtherPrefixes() {
        String sha = "7".repeat(40);
        String rows =
            sha +
            "\trefs/tags/api-v1.0.8\n" +
            sha +
            "\trefs/tags/api-v1.0.10\n" +
            sha +
            "\trefs/tags/api-v2.0.0-alpha\n" +
            sha +
            "\trefs/tags/web-v4.0.0\n";
        assertEquals("api-v1.0.10",
            HttpsGitVersionLookup.bestTag(rows, "api-"));
        assertNull(HttpsGitVersionLookup.bestTag(rows, "unknown-"));
    }

    @Test
    void authorizedOriginAndRevisionRequiredForSelfHostedProtocol() {
        GitForgeCatalogImpl catalog = new GitForgeCatalogImpl();
        GitForgeMapper mapper = mock(GitForgeMapper.class);
        ReflectionTestUtils.setField(catalog,
            "allowedOrigins",
            "https://self.example:9443,https://gitlab.com,https://name:secret@bad.example");
        ReflectionTestUtils.setField(catalog, "mapper", mapper);
        assertEquals(List.of("GITHUB", "GIT", "GITLAB"),
            catalog.origins().stream().map(ForgeOriginDto::provider).toList());
        assertThrows(UpstreamException.class, () ->
            catalog.resolve("https://self.example"));
        assertThrows(UpstreamException.class, () ->
            catalog.update(new ForgeOriginDto("https://self.example:9443", "GITHUB", 0)));
        assertThrows(UpstreamException.class, () ->
            catalog.update(new ForgeOriginDto("https://github.com", "GITLAB", 0)));
        assertThrows(UpstreamException.class, () ->
            catalog.update(new ForgeOriginDto("https://self.example:9443", "GITLAB", 1)));
    }

    @Test
    void gitlabRetainsRepositoryDownloadWhenOriginalUrlIsNotAnAsset() throws Exception {
        ForgeAssets assets = new ForgeAssets();
        ForgeHttp http = mock(ForgeHttp.class);
        ReflectionTestUtils.setField(assets, "http", http);
        String repository = "https://git.example/org/sub/project";
        String link = repository + "/-/releases/v2/downloads/lib.spk";
        String checksum = "a".repeat(64);
        when(http.checksum(URI.create(link + ".sha256"))).thenReturn(checksum);
        String entries = """
        {"links":[
          {"name":"Linux","url":"%1$s/-/jobs/1/artifacts/raw/lib.spk","direct_asset_url":"%2$s","size":120},
          {"name":"Checksum","url":"not a URL","direct_asset_url":"%2$s.sha256"},
          {"name":"invalid","url":"%1$s/other","direct_asset_url":"https://cdn.example/foreign.spk"},
          {"name":"other","url":"%1$s/other","direct_asset_url":"%1$s/-/releases/v1/downloads/old.spk"},
          {"name":"from-registry","url":"%1$s/-/packages/generic/sdk/1/source.zip","direct_asset_url":"%1$s/-/releases/v2/downloads/copy.zip"}
        ]}
        """.formatted(repository, link);
        List<UpstreamAssetDto> result = assets.read(GitForge.GITLAB,
            repository,
            "v2",
            new ObjectMapper().readTree(entries));
        assertEquals(List.of("lib.spk", "source.zip"),
            result.stream().map(UpstreamAssetDto::name).toList());
        assertEquals(link, result.getFirst().downloadUrl());
        assertEquals("sha256:" + checksum, result.getFirst().digest());
    }

    @Test
    void publicReleasePinsGitTagAndOnlyVerifiesSameRepositoryAssets() throws Exception {
        ForgeHttp http = mock(ForgeHttp.class);
        HttpsGitVersionLookup git = mock(HttpsGitVersionLookup.class);
        GitForgeCatalog catalog = mock(GitForgeCatalog.class);
        ForgeAssets assets = new ForgeAssets();
        ForgeReleases service = new ForgeReleases();
        ReflectionTestUtils.setField(service, "assets", assets);
        ReflectionTestUtils.setField(service, "http", http);
        ReflectionTestUtils.setField(service, "git", git);
        ReflectionTestUtils.setField(service, "catalog", catalog);
        ReflectionTestUtils.setField(assets, "http", http);
        String sha = "1".repeat(40);
        String digest = "2".repeat(64);
        for (GitForge provider : List.of(GitForge.GITLAB,
            GitForge.GITEE,
            GitForge.FORGEJO)) {
            String root = "https://git.example/owner/project";
            String prefix =
                provider == GitForge.GITLAB
                    ? "/-/releases/v3.1.0/downloads/"
                    : "/releases/download/v3.1.0/";
            String url = root + prefix + "artifact.spk";
            when(catalog.resolve("https://git.example")).thenReturn(new ForgeOriginDto("https://git.example", provider.name(), 1));
            when(git.lookup(root, "TAG", "v3.1.0", null)).thenReturn(new UpstreamCandidateDto("TAG", "v3.1.0", sha));
            String files = """
            [{"name":"artifact.spk","browser_download_url":"%1$s","url":"%1$s","size":12},
            {"name":"artifact.spk.sha256","browser_download_url":"%1$s.sha256","url":"%1$s.sha256"},
            {"name":"other.spk","browser_download_url":"%2$s","url":"%2$s"},
            {"name":"other.spk","browser_download_url":"%3$s","url":"%3$s"}]
            """.formatted(url,
                url.replace("owner", "different").replace("artifact", "other"),
                url
                    .replace("git.example", "other.example")
                    .replace("artifact", "other"));
            String releases = """
            [{"tag_name":"v3.1.1","draft":true},{"tag_name":"v4.0.0-rc.1"},{"tag_name":"v3.0.0"},
             {"tag_name":"v3.1.0","commit":{"id":"%s"},"assets":%s}]
            """.formatted(sha,
                provider == GitForge.GITLAB
                    ? "{\"links\":" + files + "}"
                    : files);
            URI endpoint = provider.releases(root, 1);
            when(http.releases(endpoint)).thenReturn(new ObjectMapper().readTree(releases));
            when(http.checksum(URI.create(url + ".sha256"))).thenReturn(digest + "  artifact.spk");
            assertEquals(provider,
                service.validate(root, "RELEASE", "", "", true, false));
            UpstreamCandidateDto result = service.preview(provider,
                root,
                "RELEASE",
                "",
                "",
                false,
                null);
            assertEquals(sha, result.commitSha());
            assertEquals(result, service.byTag(root, "v3.1.0"));
            assertThrows(UpstreamException.class, () ->
                service.byTag(root, "v3.1.1"));
            assertEquals(1, result.assets().size());
            assertEquals("sha256:" + digest,
                result.assets().getFirst().digest());
            when(http.checksum(URI.create(url + ".sha256"))).thenReturn(digest + "  other.spk");
            assertNull(service
                    .preview(provider, root, "RELEASE", "", "", false, null)
                    .assets()
                    .getFirst()
                    .digest());
            when(http.releases(endpoint)).thenReturn(new ObjectMapper().readTree(releases.replace(sha, "3".repeat(40))));
            assertThrows(UpstreamException.class, () ->
                service.preview(provider, root, "RELEASE", "", "", false, null));
        }
    }

    @Test
    void credentialNeverTriggersPublicApiAndGenericReleaseUsesTag() {
        ForgeReleases service = new ForgeReleases();
        HttpsGitVersionLookup git = mock(HttpsGitVersionLookup.class);
        ReflectionTestUtils.setField(service, "git", git);
        String root = "https://git.example/team/tool";
        assertEquals(GitForge.GIT,
            service.validate(root, "RELEASE", "", "", false, true));
        assertThrows(UpstreamException.class, () ->
            service.validate(root, "RELEASE", "", "", true, true));
        UpstreamCandidateDto expected = new UpstreamCandidateDto("TAG",
            "v3.1.0",
            "a".repeat(40));
        when(git.latestTag(root, "", null)).thenReturn(expected);
        assertEquals(expected,
            service.preview(GitForge.GIT, root, "RELEASE", "", "", false, null));
    }

    @Test
    void downloadRechecksSelectedProtocolAndVerifiesEveryByte(@TempDir Path directory) throws Exception {
        String origin = "https://git.example";
        String repo = origin + "/org/app";
        URI uri = URI.create(repo + "/releases/download/v1.0.0/example.spk");
        GitForgeCatalog catalog = mock(GitForgeCatalog.class);
        when(catalog.resolve(origin)).thenReturn(new ForgeOriginDto(origin, "FORGEJO", 1));
        ForgeHttp http = spy(new ForgeHttp());
        HttpsURLConnection connection = mock(HttpsURLConnection.class);
        doReturn(connection).when(http).open(uri, false);
        when(connection.getResponseCode()).thenReturn(200);
        when(connection.getInputStream()).thenReturn(new ByteArrayInputStream(new byte[] { 'a', 'b', 'c' }),
            new ByteArrayInputStream(new byte[] { 'a', 'b', 'd' }),
            new ByteArrayInputStream(new byte[] { 'a', 'b', 'c', 'd' }));
        ForgeAssets downloads = new ForgeAssets();
        ReflectionTestUtils.setField(downloads, "http", http);
        ReflectionTestUtils.setField(downloads, "catalog", catalog);
        UpstreamAssetDto asset = new UpstreamAssetDto("example.spk",
            3,
            "sha256:ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            uri.toString(),
            "forge:FORGEJO|" + repo + "|v1.0.0|asset-1");
        Path target = directory.resolve("example.spk");
        downloads.download(asset, target);
        assertEquals("abc", Files.readString(target));
        assertThrows(UpstreamException.class, () ->
            downloads.download(asset, target));
        assertThrows(UpstreamException.class, () ->
            downloads.download(asset, target));
        when(catalog.resolve(origin)).thenReturn(new ForgeOriginDto(origin, "GIT", 2));
        assertThrows(UpstreamException.class, () ->
            downloads.download(asset, target));
    }
}
