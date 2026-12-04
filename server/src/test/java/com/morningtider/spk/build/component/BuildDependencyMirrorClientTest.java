package com.morningtider.spk.build.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import com.morningtider.spk.build.dto.BuildDependencyArchiveDto.Mirror;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class BuildDependencyMirrorClientTest {

    @Test
    void acceptsDeploymentConfigurationAndRejectsOtherOriginsBeforeOpeningAConnection() {
        BuildDependencyMirrorClient client = configured("https://Mirror.example:443,https://cached.example:8443",
            "https://mirror.example=fixture-value",
            "http://proxy.example:3128");
        client.configure();
        assertEquals(List.of(new Mirror("https://mirror.example", true),
                new Mirror("https://cached.example:8443", false)),
            client.mirrors());
        assertTrue(client.usesProxy());
        for (String address : List.of("http://mirror.example/cache.tar.gz",
            "https://mirror.example:8443/cache.tar.gz",
            "https://cached.example/cache.tar.gz",
            "https://mirror.example.other.example/cache.tar.gz",
            "https://other@mirror.example/cache.tar.gz",
            "https://mirror.example/cache.tar.gz?token=fixture",
            "https://mirror.example/cache.tar.gz#fragment")) {
            BuildException failure = assertThrows(BuildException.class, () ->
                client.read(address, (stream, size) ->
                    fail("Untrusted destination was accepted")));
            assertEquals(BuildErrorCode.BUILD_DEPENDENCY_MIRROR_FORBIDDEN.getCode(),
                failure.getErrorCode());
        }
    }

    @Test
    void requiresEachTokenToBelongToAnAllowedOriginAndRejectsProxyCredentialsInTheUrl() {
        BuildDependencyMirrorClient wrongMirror = configured("https://mirror.example",
            "https://elsewhere.example=fixture-value",
            "");
        assertThrows(IllegalArgumentException.class, wrongMirror::configure);
        BuildDependencyMirrorClient wrongProxy = configured("https://mirror.example",
            "",
            "http://user@proxy.example:3128");
        assertThrows(IllegalArgumentException.class, wrongProxy::configure);
    }

    private BuildDependencyMirrorClient configured(String origins,
        String tokens,
        String proxy) {
        BuildDependencyMirrorClient client = new BuildDependencyMirrorClient();
        ReflectionTestUtils.setField(client, "allowedOrigins", origins);
        ReflectionTestUtils.setField(client, "tokenConfiguration", tokens);
        ReflectionTestUtils.setField(client, "proxyAddress", proxy);
        return client;
    }
}
