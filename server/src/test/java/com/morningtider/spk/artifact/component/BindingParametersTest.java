package com.morningtider.spk.artifact.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** 保证受信旧定义可以无损回放，表单只能修改当前协议明确支持的标量。 */
class BindingParametersTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static JsonNode groups;
    private static JsonNode contracts;

    @BeforeAll
    static void fixtures() throws IOException {
        Path base = Path.of("../worker/tests/fixtures/legacy");
        groups = JSON.readTree(base.resolve("acceptance-extensions.json").toFile());
        contracts = JSON.readTree(base.resolve("upgrade-contracts.json").toFile());
    }

    private ObjectNode application(String name) {
        return JSON.createObjectNode().set("profile",
            groups.path("profiles").required(name).deepCopy());
    }

    private ObjectNode migration() {
        JsonNode contract = contracts.elements().next();
        ObjectNode result = JSON.createObjectNode();
        result.set("contract", contract.deepCopy());
        result.set("profile",
            groups
                .path("migrations")
                .required(contract.path("verifier").textValue())
                .deepCopy());
        return result;
    }

    private void reject(ObjectNode definition, JsonNode values) {
        assertThrows(IllegalArgumentException.class, () ->
            BindingParameters.apply(definition, values));
    }

    @Test
    void everyLegacyBindingHasAnEditableProjectionAndRoundTrips() {
        for (ObjectNode definition : List.of(application("queue"),
            application("notes"),
            application("media"),
            application("stores"),
            application("database"),
            migration())) {
            ObjectNode values = BindingParameters.values(definition);
            assertFalse(values.isEmpty());
            HashSet<String> seen = new HashSet<>();
            for (BindingParameters.Field field : BindingParameters.fields(definition)) {
                assertTrue(seen.add(field.path()));
                assertFalse(field.label().isBlank() || field.group().isBlank());
                JsonNode value = values.required(field.path());
                if (field.type().equals("integer")) {
                    assertTrue(value.isIntegralNumber());
                    assertTrue(field.minimum() <= value.longValue() &&
                            field.maximum() >= value.longValue());
                } else {
                    assertEquals("string", field.type());
                    assertTrue(value.isTextual() && !value.textValue().isBlank());
                }
            }
            assertEquals(values.size(), seen.size());
            ObjectNode copy = BindingParameters.apply(definition, values);
            assertEquals(definition, copy);
            assertNotSame(definition.get("profile"), copy.get("profile"));
        }
    }

    @Test
    void httpKeepsTrustedDetailsAndDoesNotExposeTemplatesOrQueryStrings() {
        ObjectNode queue = application("queue");
        ObjectNode values = BindingParameters.values(queue);
        assertFalse(values.has("/profile/http/port"));
        assertFalse(values.toString().contains("Referer"));
        assertFalse(values.toString().contains("queueing_enabled"));
        String attempts = "/profile/http/groups/ready/0/attempts";
        ObjectNode next = BindingParameters.apply(queue,
            values.put(attempts, 120));
        assertEquals(120, next.at(attempts).intValue());
        assertEquals(100, queue.at(attempts).intValue());
        reject(queue, values.put(attempts, 121));
        ObjectNode media = application("media");
        ObjectNode exposed = BindingParameters.values(media);
        assertFalse(exposed.has("/profile/http/groups/seed/5/path"));
        assertFalse(exposed.has("/profile/http/groups/check/0/path"));
        assertFalse(exposed.toString().contains("Authorization"));
        String api = "/profile/http/groups/ready/0/path";
        BindingParameters.apply(media,
            exposed
                .put(api, "status/v2")
                .put("/profile/http/prefix", "/service/v2/"));
        reject(media, exposed.put(api, "/different"));
        reject(media, exposed.put(api, "probe?key=secret"));
        reject(media,
            exposed.put(api, "status").put("/profile/http/prefix", "//another/"));
    }

    @Test
    void requiresAllAndOnlyTheOriginalTypedParameters() {
        ObjectNode notes = application("notes");
        reject(notes, null);
        reject(notes, JSON.createArrayNode());
        ObjectNode values = BindingParameters.values(notes);
        String port = "/profile/http/port";
        BindingParameters.apply(notes,
            values.put(port, 65535).put("/profile/curl/path", "/ready"));
        reject(notes, values.put(port, 65536));
        reject(notes, values.put(port, 0));
        reject(notes, values.put(port, 80.0));
        reject(notes, values.put(port, "80"));
        reject(notes, values.put(port, true));
        reject(notes,
            values.put(port, BigInteger.ONE.shiftLeft(64).add(BigInteger.ONE)));
        reject(notes, values.putNull(port));
        values.remove(port);
        reject(notes, values);
        reject(notes, values.put("/profile/runnerImage", "other"));
        reject(notes, values.put(port, 80));
        reject(notes,
            BindingParameters.values(notes).put("/profile/http/timeout", 61));
    }

    @Test
    void aliasesRemainBoundToTheSameInterpreterAndCannotOverwriteAnotherPath() {
        ObjectNode stores = application("stores");
        String python = "/profile/aliases/python";
        String node = "/profile/aliases/node";
        String path = "runtime/target/bin/python3.13";
        ObjectNode values = BindingParameters.values(stores);
        assertFalse(values.toString().contains("PYTHONPATH"));
        ObjectNode updated = BindingParameters.apply(stores,
            values.put(python, path).put(node, "js/target/bin/node"));
        assertEquals("python",
            updated.at("/profile/aliases").path(path).textValue());
        assertEquals("node",
            updated
                .at("/profile/aliases")
                .path("js/target/bin/node")
                .textValue());
        assertEquals(values, BindingParameters.values(updated));
        reject(stores, values.put(python, "js/target/bin/node"));
        reject(stores, values.put(python, "runtime/python3"));
        ((ObjectNode) stores.at("/profile/aliases")).put(path, "other");
        reject(stores, values.put(python, path));
    }

    @Test
    void disallowsUntrustedPathsOrDuplicateRequiredEntries() {
        ObjectNode stores = application("stores");
        for (String path : List.of("",
            " ",
            "/abs",
            "../x",
            "a/../b",
            "a/./b",
            "a//b",
            "a\\b",
            "a/",
            "a\nb",
            "x;exit",
            "a$()",
            "-flag",
            "a%2fb",
            "x".repeat(257))) {
            reject(stores,
                BindingParameters.values(stores).put("/profile/marker/payload",
                    path));
        }
        reject(stores,
            BindingParameters.values(stores).put("/profile/backup/directories/0",
                "plugins"));
        ObjectNode database = application("database");
        ObjectNode values = BindingParameters.values(database);
        reject(database, values.put("/profile/postgres/major", 17));
        values.put("/profile/postgres/major", 19);
        String extension = "/profile/postgres/extensions/0";
        reject(database, values.put(extension, "pg_trgm"));
        reject(database, values.put(extension, "a\";"));
        ObjectNode result = BindingParameters.apply(database,
            values.put(extension, "example_ext"));
        assertEquals("example_ext", result.at(extension).textValue());
        assertEquals("unaccent", database.at(extension).textValue());
    }

    @Test
    void migrationOnlyChangesPathsAndTheExistingDependencyVersion() {
        ObjectNode migration = migration();
        ObjectNode values = BindingParameters.values(migration);
        assertFalse(values.has("/profile/http/port"));
        assertFalse(values.has("/contract/policy"));
        assertFalse(values.has("/profile/runnerImage"));
        assertFalse(values.toString().contains("secrets"));
        String dependency = "/contract/dependency";
        String name = values.get(dependency).asText().split(">=")[0];
        values.put(dependency, name + ">=18.8-20000");
        values.put("/profile/sourceTools", "tools/native");
        ObjectNode result = BindingParameters.apply(migration, values);
        assertEquals("tools/native",
            result.at("/profile/sourceTools").asText());
        assertEquals(migration.at("/contract/checks"),
            result.at("/contract/checks"));
        reject(migration,
            values.deepCopy().put("/contract/checks/0", "ignored"));
        reject(migration,
            values
                .deepCopy()
                .put("/contract/receipt",
                    migration.at("/contract/policy").asText() + "/receipt"));
        reject(migration,
            values
                .deepCopy()
                .put("/contract/inventory",
                    values.get("/contract/metadata").asText()));
        reject(migration, values.put(dependency, "other>=18"));
        reject(migration, values.put(dependency, name + ">=18:other"));
    }
}
