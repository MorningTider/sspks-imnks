package com.morningtider.spk.upstream.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.artifact.support.SpkInspector;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.test.util.ReflectionTestUtils;

/** 仅对本地固定 Git 对象和隔离输出执行静态识别，不下载、不运行仓库脚本。 */
@EnabledIfEnvironmentVariable(named = "SPK_VERIFICATION_MATRIX", matches = ".+")
class FixedRepositoryMatrixTest {

    @Test
    void inspectPinnedRepositoriesAndLocalPackages() throws Exception {
        Path root = Path.of(System.getenv("SPK_VERIFICATION_MATRIX")).toRealPath();
        ObjectMapper mapper = new ObjectMapper();
        HttpsGitVersionLookup git = new HttpsGitVersionLookup();
        ReflectionTestUtils.setField(git, "httpsProxy", "");
        ReflectionTestUtils.setField(git, "caFile", "");
        UpstreamAnalysisServiceImpl service = new UpstreamAnalysisServiceImpl();
        ReflectionTestUtils.setField(service, "objectMapper", mapper);
        var results = new ArrayList<>();
        var pinned = Files.readAllLines(root.resolve("pins.txt"));
        assertEquals(24, pinned.size());
        boolean strict = "1".equals(System.getenv("SPK_VERIFICATION_MATRIX_STRICT"));
        var repositories = new HashSet<String>();
        int i = 0;
        for (String line : pinned) {
            String[] pair = line.split(" ");
            assertEquals(2, pair.length);
            assertTrue(repositories.add(pair[0]),
                "Duplicate repository " + pair[0]);
            assertTrue(pair[0].matches("[a-zA-Z0-9_.-]+/[a-zA-Z0-9_.-]+") &&
                    pair[1].matches("[0-9a-f]{40}"));
            Path repository = root
                .resolve("repos")
                .resolve(pair[0].replace('/', '-'));
            var files = git.inspectCommit(repository, pair[1], null);
            var locations = service.buildLocations(files);
            Path spk = root.resolve("sample" + ++i + ".spk");
            boolean packaged = Files.isRegularFile(spk);
            if (strict) {
                assertTrue(packaged, "Missing " + spk);
                assertTrue(locations
                        .stream()
                        .anyMatch(location -> !location.templates().isEmpty()),
                    "No build candidate for " + pair[0]);
            }
            if (packaged) assertEquals("matrix" + i,
                SpkInspector.inspectForStorage(spk).fields().get("package"));
            results.add(Map.of("sample",
                    pair[0],
                    "commit",
                    pair[1],
                    "locations",
                    locations,
                    "packaged",
                    packaged));
        }
        assertEquals(24, results.size());
        mapper
            .writerWithDefaultPrettyPrinter()
            .writeValue(root.resolve("inspection.json").toFile(), results);
    }
}
