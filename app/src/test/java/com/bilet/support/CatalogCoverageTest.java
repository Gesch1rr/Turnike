package com.bilet.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

public class CatalogCoverageTest {

    private static final Pattern CATALOG_ID = Pattern.compile("^\\|\\s*([A-Z]+-\\d+)\\s*\\|");
    private static final Pattern TEST_METHOD = Pattern.compile("\\b([A-Z]+_\\d+)[a-z]?_[A-Za-z0-9_]*\\s*\\(");
    private static final Pattern TAG_ID = Pattern.compile("@Tag\\(\\s*\"([A-Z]+[-_]\\d+)[a-z]?\"\\s*\\)");

    @Test
    void catalogCoverageReport() throws IOException {
        Path catalogPath = resolveCatalogPath();
        assertThat(catalogPath).as("docs/edge-cases.md must exist").exists();

        Set<String> expectedIds = readCatalogIds(catalogPath);
        assertThat(expectedIds).hasSize(141);

        Path testRoot = resolveTestRoot();
        Set<String> coveredIds = scanCoveredIds(testRoot);

        List<String> missing = expectedIds.stream()
                .filter(id -> !coveredIds.contains(id))
                .toList();

        System.out.printf("Catalog coverage: %d/%d covered, %d missing%n",
                expectedIds.size() - missing.size(), expectedIds.size(), missing.size());
        if (!missing.isEmpty()) {
            System.out.println("Missing IDs: " + String.join(", ", missing));
        }

        if (Boolean.getBoolean("katalog.zorunlu")) {
            assertThat(missing).as("Uncovered edge-case IDs").isEmpty();
        }
    }

    private static Path resolveCatalogPath() {
        Path direct = Path.of("docs/edge-cases.md");
        if (Files.isRegularFile(direct)) {
            return direct;
        }
        Path parent = Path.of("../docs/edge-cases.md");
        if (Files.isRegularFile(parent)) {
            return parent;
        }
        return direct;
    }

    private static Path resolveTestRoot() {
        Path direct = Path.of("src/test/java");
        if (Files.isDirectory(direct)) {
            return direct;
        }
        return Path.of("app/src/test/java");
    }

    private static Set<String> readCatalogIds(Path path) throws IOException {
        Set<String> ids = new LinkedHashSet<>();
        for (String line : Files.readAllLines(path, StandardCharsets.UTF_8)) {
            Matcher matcher = CATALOG_ID.matcher(line);
            if (matcher.find()) {
                ids.add(matcher.group(1));
            }
        }
        return ids;
    }

    private static Set<String> scanCoveredIds(Path root) throws IOException {
        Set<String> covered = new LinkedHashSet<>();
        if (!Files.isDirectory(root)) {
            return covered;
        }
        try (Stream<Path> files = Files.walk(root)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String content = Files.readString(file, StandardCharsets.UTF_8);
                Matcher methodMatcher = TEST_METHOD.matcher(content);
                while (methodMatcher.find()) {
                    covered.add(methodMatcher.group(1).replace('_', '-'));
                }
                Matcher tagMatcher = TAG_ID.matcher(content);
                while (tagMatcher.find()) {
                    covered.add(tagMatcher.group(1).replace('_', '-'));
                }
            }
        }
        return covered;
    }
}
