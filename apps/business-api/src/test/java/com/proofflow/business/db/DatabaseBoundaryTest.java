package com.proofflow.business.db;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.ToolProvider;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class DatabaseBoundaryTest {
    private static final List<String> FORBIDDEN_INTERNAL_PREFIXES = List.of(
        "java/sql/",
        "javax/sql/",
        "org/springframework/jdbc/",
        "org/springframework/boot/jdbc/",
        "org/springframework/transaction/",
        "org/springframework/dao/",
        "com/zaxxer/hikari/",
        "com/mysql/"
    );

    @Test
    void preventsDirectJdbcOrDataSourceUsageOutsideDbPackage() throws IOException {
        Path classesRoot = Path.of("target/classes");
        assertThat(Files.isDirectory(classesRoot)).isTrue();

        List<String> violations;
        try (Stream<Path> files = Files.walk(classesRoot)) {
            violations = files
                .filter(Files::isRegularFile)
                .filter(path -> path.toString().endsWith(".class"))
                .flatMap(path -> findClassViolations(classesRoot, path).stream())
                .toList();
        }

        assertThat(violations)
            .as("All database access outside com.proofflow.business.db must go through DatabaseService")
            .isEmpty();
    }

    @Test
    void detectsIndirectDataSourceLeakViaVarInference(@TempDir Path tempDir) throws IOException {
        Path src = tempDir.resolve("com/proofflow/leak/SneakyLeak.java");
        Files.createDirectories(src.getParent());
        Files.writeString(src, """
            package com.proofflow.leak;
            import org.springframework.boot.jdbc.DataSourceBuilder;
            public class SneakyLeak {
                public void run() throws Exception {
                    var ds = DataSourceBuilder.create().build();
                    try (var conn = ds.getConnection(); var stmt = conn.createStatement()) {
                        stmt.execute("SELECT 1");
                    }
                }
            }
            """);

        var compiler = ToolProvider.getSystemJavaCompiler();
        assertThat(compiler.run(null, null, null, "-d", tempDir.toString(), src.toString())).isZero();

        Path compiled = tempDir.resolve("com/proofflow/leak/SneakyLeak.class");
        List<String> violations = findClassViolations(tempDir, compiled);
        assertThat(violations).anyMatch(msg -> msg.contains("org/springframework/boot/jdbc/"));
        assertThat(violations).anyMatch(msg -> msg.contains("javax/sql/"));
        assertThat(violations).anyMatch(msg -> msg.contains("java/sql/"));
    }

    private static List<String> findClassViolations(Path classesRoot, Path classFile) {
        try {
            byte[] bytes = Files.readAllBytes(classFile);
            var parsed = readConstantPoolRefs(bytes);
            if (parsed.internalClassName().startsWith("com/proofflow/business/db/")) {
                return List.of();
            }
            String relative = classesRoot.relativize(classFile).toString().replace('\\', '/');
            var violations = new LinkedHashSet<String>();
            for (String ref : parsed.referencedDescriptors()) {
                for (String prefix : FORBIDDEN_INTERNAL_PREFIXES) {
                    if (ref.contains(prefix)) {
                        violations.add(relative + " references " + prefix + " (" + ref + ")");
                    }
                }
            }
            return List.copyOf(violations);
        } catch (IOException error) {
            throw new IllegalStateException("Could not inspect class file " + classFile, error);
        }
    }

    private static ClassRefs readConstantPoolRefs(byte[] bytes) throws IOException {
        var in = new DataInputStream(new ByteArrayInputStream(bytes));
        int magic = in.readInt();
        if (magic != 0xCAFEBABE) {
            throw new IOException("Invalid class magic: " + Integer.toHexString(magic));
        }
        in.readUnsignedShort(); // minor
        in.readUnsignedShort(); // major
        int cpCount = in.readUnsignedShort();

        String[] utf8 = new String[cpCount];
        int[] classNameByCpIndex = new int[cpCount];
        List<Integer> descriptorIndices = new ArrayList<>();

        for (int index = 1; index < cpCount; index++) {
            int tag = in.readUnsignedByte();
            switch (tag) {
                case 1 -> utf8[index] = in.readUTF();
                case 3, 4 -> in.skipBytes(4);
                case 5, 6 -> {
                    in.skipBytes(8);
                    index++; // Long and Double occupy two constant-pool slots.
                }
                case 7 -> classNameByCpIndex[index] = in.readUnsignedShort();
                case 8, 16, 19, 20 -> in.skipBytes(2);
                case 9, 10, 11, 17, 18 -> in.skipBytes(4);
                case 12 -> {
                    in.readUnsignedShort(); // name_index
                    descriptorIndices.add(in.readUnsignedShort());
                }
                case 15 -> in.skipBytes(3);
                default -> throw new IOException("Unsupported constant pool tag: " + tag);
            }
        }

        in.readUnsignedShort(); // access_flags
        int thisClassCpIndex = in.readUnsignedShort();
        String thisName = utf8[classNameByCpIndex[thisClassCpIndex]];

        var refs = new LinkedHashSet<String>();
        for (int nameIdx : classNameByCpIndex) {
            if (nameIdx > 0 && utf8[nameIdx] != null) {
                refs.add(utf8[nameIdx]);
            }
        }
        for (int descIdx : descriptorIndices) {
            if (utf8[descIdx] != null) {
                refs.add(utf8[descIdx]);
            }
        }
        return new ClassRefs(thisName == null ? "" : thisName, refs);
    }

    private record ClassRefs(String internalClassName, Set<String> referencedDescriptors) {}
}
