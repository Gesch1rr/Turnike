package com.bilet.e2e;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;

final class ProjectFiles {

    private static final Path ROOT = findRoot();

    private ProjectFiles() {}

    static Path jarOf(String module) {
        Path target = ROOT.resolve(module).resolve("target");
        if (Files.isDirectory(target)) {
            try (DirectoryStream<Path> jars = Files.newDirectoryStream(target, module + "-*.jar")) {
                for (Path jar : jars) {
                    return jar;
                }
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        throw new IllegalStateException("No jar in " + target + ", run ./mvnw -DskipTests package first");
    }

    static String read(String relativePath) {
        try {
            return Files.readString(ROOT.resolve(relativePath));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static Path newLogFile(String name) {
        Path file = ROOT.resolve("app/target/e2e").resolve(name + ".log");
        try {
            Files.createDirectories(file.getParent());
            return Files.writeString(file, "");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Path findRoot() {
        Path current = Path.of("").toAbsolutePath();
        return Files.isDirectory(current.resolve("fake-psp")) ? current : current.getParent();
    }
}
