package com.morningtider.spk.source.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.source.dto.FeedAdapterDto;
import com.morningtider.spk.source.dto.FeedProbeDto;
import com.morningtider.spk.source.exception.ExternalSourceException;
import com.morningtider.spk.source.mapper.ExternalSourceConfigMapper.Feed;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

/** 用固定样本核对请求、端口、字段映射和解析过滤。 */
class FeedAdapterTest {

    private final FeedAdapter adapter = new FeedAdapter();
    private final PublicFeedParser parser = new PublicFeedParser();
    private URI target;
    private String body;
    private String sample;
    private int attempts;

    @BeforeEach
    void prepare() {
        ExternalCatalogClient client = new ExternalCatalogClient() {
            @Override
            byte[] directory(URI uri,
                String type,
                byte[] form,
                Map<String, String> headers,
                int timeout) throws IOException {
                target = uri;
                assertEquals(1200, timeout);
                assertEquals("chs", headers.get("Accept-Language"));
                body =
                    form == null
                        ? ""
                        : new String(form, StandardCharsets.UTF_8);
                if (++attempts == 1) throw new IOException("timeout");
                return sample.getBytes(StandardCharsets.UTF_8);
            }
        };
        ReflectionTestUtils.setField(client, "packageHosts", "");
        ReflectionTestUtils.setField(parser, "client", client);
        ReflectionTestUtils.setField(adapter, "parser", parser);
        ReflectionTestUtils.setField(adapter, "json", new ObjectMapper());
        ReflectionTestUtils.setField(adapter, "client", client);
    }

    private Feed feed(String method,
        String format,
        String rows,
        Map<String, String> fields) {
        FeedAdapterDto dto = new FeedAdapterDto(method,
            format,
            true,
            Map.of("model", "{unique}"),
            Map.of("Accept-Language", "{language}"),
            rows,
            fields,
            1200,
            1);
        return new Feed("id",
            "alias",
            "https://one.example:8880/catalog",
            "7.4-90080",
            false,
            1,
            "",
            "",
            false,
            "revision",
            adapter.encode(dto));
    }

    @Test
    void postJsonSelectsAllowedItemsOnly() {
        sample = """
        {"data":{"items":[{"id":"abc","author":"原开发者","version":"1.2","bytes":23,"url":"files/a.spk","md5":"abcd1234abcd1234abcd1234abcd1234","token":"hidden"},
        {"id":"def","version":"1.2","bytes":23,"url":"https://other.example/x","md5":"abcd1234abcd1234abcd1234abcd1234"}]}}
        """;
        Feed source = feed("POST",
            "JSON",
            "/data/items",
            Map.of("package",
                "/id",
                "version",
                "/version",
                "size",
                "/bytes",
                "link",
                "/url",
                "md5",
                "/md5",
                "maintainer",
                "/author"));
        FeedProbeDto probe = adapter.test(source);
        assertEquals(2, attempts);
        assertEquals(2, probe.total());
        assertEquals(1, probe.accepted());
        assertFalse(probe.toString().contains("token"));
        assertFalse(probe.toString().contains("hidden"));
        assertTrue(body.contains("model=synology_geminilake_920%2B"));
        assertTrue(body.contains("build=90080"));
        assertEquals("https://one.example:8880/catalog", target.toString());
        PublicFeedParser.Directory directory = parser.parse(source,
            adapter.read(source, "chs").entries());
        assertEquals("原开发者",
            directory.items().getFirst().original().path("maintainer").asText());
        assertEquals("https://one.example:8880/files/a.spk",
            directory.items().getFirst().original().path("link").asText());
    }

    @Test
    void htmlCssOnlyReadsTheProvidedPage() {
        sample = """
        <article class="unit" data-id="one" data-md5="abcd1234abcd1234abcd1234abcd1234"><a href="/one.spk">链接</a><b>1.2</b><span>12</span></article>
        """;
        Feed source = feed("GET",
            "HTML",
            "article.unit",
            Map.of("package",
                "@data-id",
                "md5",
                "@data-md5",
                "version",
                "b",
                "size",
                "span",
                "link",
                "a@href"));
        assertEquals(1, adapter.test(source).accepted());
        assertTrue(target.toString().contains("language=chs"));
        assertEquals("", body);
        sample = "<html><title>Web Station</title></html>";
        assertThrows(ExternalSourceException.class, () -> adapter.test(source));
    }

    @Test
    void rejectsCredentialsHeaderInjectionAndScripts() {
        for (Map<String, String> headers : List.of(Map.of("Authorization", "private"),
            Map.of("Host", "other.example"),
            Map.of("Accept", "abc\r\nother:value"))) {
            assertThrows(ExternalSourceException.class, () ->
                adapter.encode(new FeedAdapterDto("GET",
                        "DSM",
                        false,
                        Map.of(),
                        headers,
                        "",
                        Map.of(),
                        2500,
                        0)));
        }
        assertThrows(ExternalSourceException.class, () ->
            feed("GET", "HTML", "a:matches(.*)", Map.of()));
        assertThrows(ExternalSourceException.class, () ->
            feed("GET", "JSON", "/items", Map.of("package", "/id")));
        assertEquals(0, attempts);
    }
}
