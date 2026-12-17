package com.morningtider.spk.upstream.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;

class AnalysisTemplatesTest {

    @Test
    void reportsAmbiguityWithoutGuessingAnEntrypoint() {
        assertEquals(List.of(),
            UpstreamAnalysisServiceImpl.templates(List.of("package.json")));
        assertEquals(List.of("npm", "pnpm", "pip", "buildkit"),
            UpstreamAnalysisServiceImpl.templates(List.of("package.json",
                    "package-lock.json",
                    "pnpm-lock.yaml",
                    "Dockerfile",
                    "requirements.txt")));
        assertEquals(List.of("maven", "python", "gradle", "go", "cargo", "cmake"),
            UpstreamAnalysisServiceImpl.templates(List.of("pom.xml",
                    "pyproject.toml",
                    "requirements.txt",
                    "build.gradle.kts",
                    "go.mod",
                    "Cargo.toml",
                    "CMakeLists.txt")));
    }
}
