package com.proofflow.business.db;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class DatabaseBoundaryTest {
    private static final List<String> FORBIDDEN_PREFIXES = List.of(
        "java.sql.",
        "javax.sql.",
        "org.springframework.jdbc.",
        "com.zaxxer.hikari."
    );

    @Test
    void preventsDirectJdbcOrDataSourceUsageOutsideDbPackage() throws IOException {
        Path root = Path.of("src/main/java/com/proofflow/business");
        assertThat(Files.isDirectory(root)).isTrue();

        List<String> violations;
        try (Stream<Path> files = Files.walk(root)) {
            violations = files
                .filter(Files::isRegularFile)
                .filter(path -> path.toString().endsWith(".java"))
                .filter(path -> !root.relativize(path).startsWith("db"))
                .flatMap(path -> findViolations(root, path).stream())
                .toList();
        }

        assertThat(violations)
            .as("All database access outside com.proofflow.business.db must go through DatabaseService")
            .isEmpty();
    }

    private static List<String> findViolations(Path root, Path file) {
        try {
            String source = Files.readString(file);
            String relative = root.relativize(file).toString().replace('\\', '/');
            return FORBIDDEN_PREFIXES.stream()
                .filter(source::contains)
                .map(prefix -> relative + " references " + prefix)
                .toList();
        } catch (IOException error) {
            throw new IllegalStateException("Could not read source file " + file, error);
        }
    }
}
