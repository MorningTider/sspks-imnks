package com.morningtider.spk.source;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.source.component.ExternalCatalogClient;
import com.morningtider.spk.source.dto.ExternalCatalogMatchDto;
import com.morningtider.spk.source.dto.ExternalCatalogTargetDto;
import com.morningtider.spk.source.exception.ExternalSourceException;
import com.morningtider.spk.source.service.impl.ExternalCatalogServiceImpl;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class ExternalCatalogServiceTest {

    @Test
    void requestsDs920FirmwareWithoutReencodingTheExistingQuery() {
        URI requested = URI.create("https://packages.example/dsm?channel=public%2Btest" +
                "&unique=synology_geminilake_920%2B&arch=geminilake&major=7&minor=2" +
                "&build=72806&package_update_channel=stable&language=chs");
        byte[] catalog = "{\"packages\":[]}".getBytes(StandardCharsets.UTF_8);
        ExternalCatalogClient client = new ExternalCatalogClient() {
            @Override
            public byte[] fetch(URI uri, String token) {
                assertEquals(requested, uri);
                assertEquals("fixture-token", token);
                return catalog;
            }
        };
        ExternalCatalogServiceImpl service = new ExternalCatalogServiceImpl();
        ReflectionTestUtils.setField(service, "externalCatalogClient", client);
        ReflectionTestUtils.setField(service,
            "objectMapper",
            new ObjectMapper());

        assertArrayEquals(catalog,
            service.fetchSnapshot("https://packages.example/dsm?channel=public%2Btest",
                "7.2-72806",
                "fixture-token"));
    }

    @Test
    void usesSelectedDeviceForSingleTargetQueriesAndRejectsMalformedIdentifiers() {
        List<URI> requests = new ArrayList<>();
        ExternalCatalogClient client = new ExternalCatalogClient() {
            @Override
            public byte[] fetch(URI uri, String token) {
                requests.add(uri);
                return "{\"packages\":[]}".getBytes(StandardCharsets.UTF_8);
            }
        };
        ExternalCatalogServiceImpl service = new ExternalCatalogServiceImpl();
        ReflectionTestUtils.setField(service, "externalCatalogClient", client);
        ReflectionTestUtils.setField(service,
            "objectMapper",
            new ObjectMapper());
        String source =
            "https://packages.example/dsm?unique=previous&arch=previous";
        service.fetchSnapshot(source,
            "7.3-82410",
            null,
            "synology_armv8_sample");
        service.fetchSnapshot(source,
            "7.4-90080",
            null,
            "synology_x86_64_sample+");
        assertTrue(requests
                .getFirst()
                .getRawQuery()
                .contains("unique=synology_armv8_sample&arch=armv8&major=7&minor=3&build=82410"));
        assertTrue(requests
                .getLast()
                .getRawQuery()
                .contains("unique=synology_x86_64_sample%2B&arch=x86_64&major=7&minor=4&build=90080"));
        assertThrows(ExternalSourceException.class, () ->
            service.fetchSnapshot(source, "7.4-90080", null, "invalid"));
        assertEquals(2, requests.size());
    }

    @Test
    void mergesIdenticalVariantsAndKeepsArchitectureAndContentDifferences() {
        List<URI> queries = new ArrayList<>();
        ExternalCatalogClient client = new ExternalCatalogClient() {
            @Override
            public byte[] fetch(URI uri, String token) {
                assertEquals("fixture-token", token);
                queries.add(uri);
                String shared = "aa".repeat(16);
                String other = "bb".repeat(16);
                return """
                {"packages":[{"package":"demo","version":"1.0-1","size":42,
                "link":"https://packages.example/one.spk","md5":"%s"},
                {"package":"demo","version":"1.0-1","size":42,
                "link":"https://packages.example/two.spk","md5":"%s"}]}
                """
                    .formatted(shared, other)
                    .getBytes(StandardCharsets.UTF_8);
            }
        };
        ExternalCatalogServiceImpl service = new ExternalCatalogServiceImpl();
        ReflectionTestUtils.setField(service, "externalCatalogClient", client);
        ReflectionTestUtils.setField(service,
            "objectMapper",
            new ObjectMapper());
        ExternalCatalogTargetDto first = new ExternalCatalogTargetDto("synology_geminilake_920+",
            "geminilake",
            "7.4-90080");
        ExternalCatalogTargetDto second = new ExternalCatalogTargetDto("synology_geminilake_920+",
            "geminilake",
            "7.2-72806");
        ExternalCatalogTargetDto third = new ExternalCatalogTargetDto("synology_fixture_example",
            "fixture",
            "7.2-72806");
        List<ExternalCatalogMatchDto> merged = service.queryMatrix("https://packages.example/dsm",
            List.of(first, second, first, third),
            "fixture-token");

        assertEquals(3, queries.size());
        assertTrue(queries
                .getFirst()
                .getRawQuery()
                .contains("unique=synology_geminilake_920%2B"));
        assertEquals(4, merged.size());
        assertEquals(List.of(first, second), merged.getFirst().targets());
        assertEquals("bb".repeat(16), merged.get(1).entry().md5());
        assertEquals("fixture", merged.get(2).arch());
        assertEquals(List.of(third), merged.get(2).targets());

        ExternalCatalogTargetDto generic = new ExternalCatalogTargetDto("synology_x86_64_lab.2+",
            "x86_64",
            "7.4-90080");
        assertEquals(List.of(generic),
            service.validateMatrix("https://packages.example/dsm",
                List.of(generic)));

        ExternalCatalogTargetDto invalid = new ExternalCatalogTargetDto("synology_geminilake_920+",
            "fixture",
            "7.2-72806");
        assertThrows(ExternalSourceException.class, () ->
            service.queryMatrix("https://packages.example/dsm",
                List.of(first, invalid),
                "fixture-token"));
        assertEquals(3, queries.size());
    }

    @Test
    void blocksUnlistedHostsAndInsecureOriginsBeforeConnecting() {
        ExternalCatalogClient client = new ExternalCatalogClient();
        ReflectionTestUtils.setField(client,
            "configuredHosts",
            "packages.example");
        for (String url : new String[] {
            "https://other.example/dsm",
            "http://packages.example/dsm",
            "https://packages.example:8443/dsm",
            "https://user@packages.example/dsm",
        }) {
            ExternalSourceException error = assertThrows(ExternalSourceException.class,
                () -> client.fetch(URI.create(url)));
            assertEquals("0060004", error.getErrorCode());
        }
    }
}
