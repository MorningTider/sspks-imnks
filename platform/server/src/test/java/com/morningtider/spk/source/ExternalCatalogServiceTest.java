package com.morningtider.spk.source;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.source.component.ExternalCatalogClient;
import com.morningtider.spk.source.exception.ExternalSourceException;
import com.morningtider.spk.source.service.impl.ExternalCatalogServiceImpl;
import java.net.URI;
import java.nio.charset.StandardCharsets;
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
