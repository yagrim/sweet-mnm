package org.mnm;

import java.io.File;
import java.io.IOException;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

class ReachabilityMetadataResourcesTest {

    private static final Path METADATA = Path.of("src/main/resources/META-INF/native-image/reachability-metadata.json");

    private static final List<String> CLASSPATH_RESOURCES = classpathResources();

    // build.gradle adds the sqlite-jdbc natives only for the current OS.
    private static final String SQLITE_LINUX_NATIVES = "org/sqlite/native/Linux/";
    private static final String SQLITE_WINDOWS_NATIVES = "org/sqlite/native/Windows/";

    record ResourceGlob(String module, String glob) {
    }

    static Stream<Named<ResourceGlob>> resourceGlobs() throws IOException {
        try (Reader reader = Files.newBufferedReader(METADATA)) {
            final JsonObject root = JsonParser.parseReader(reader).getAsJsonObject();
            return root.getAsJsonArray("resources").asList().stream()
                .map(JsonElement::getAsJsonObject)
                .filter(resource -> resource.has("glob"))
                .map(resource -> new ResourceGlob(
                    resource.has("module") ? resource.get("module").getAsString() : null,
                    resource.get("glob").getAsString()))
                .map(resourceGlob -> Named.of(resourceGlob.toString(), resourceGlob))
                .toList()
                .stream();
        }
    }

    @ParameterizedTest
    @MethodSource("resourceGlobs")
    void shouldFindResourceForEachGlob(ResourceGlob resourceGlob) throws IOException {
        assumeFalse(resourceGlob.glob().startsWith(SQLITE_LINUX_NATIVES) && !OS.LINUX.isCurrentOs(), "Linux only");
        assumeFalse(resourceGlob.glob().startsWith(SQLITE_WINDOWS_NATIVES) && !OS.WINDOWS.isCurrentOs(), "Windows only");

        final Pattern pattern = globToRegex(resourceGlob.glob());

        final List<String> candidates = resourceGlob.module() == null
            ? CLASSPATH_RESOURCES
            : moduleResources(resourceGlob.module());

        assertThat(candidates)
            .as("resources that match '%s' in %s", resourceGlob.glob(),
                resourceGlob.module() == null ? "the classpath" : "module " + resourceGlob.module())
            .anyMatch(resource -> pattern.matcher(resource).matches());
    }

    private static List<String> classpathResources() {
        final List<String> resources = new ArrayList<>();
        for (String entry : System.getProperty("java.class.path").split(File.pathSeparator)) {
            final Path path = Path.of(entry);
            try {
                if (Files.isDirectory(path)) {
                    try (Stream<Path> files = Files.walk(path)) {
                        files.filter(Files::isRegularFile)
                            .map(file -> path.relativize(file).toString().replace(File.separatorChar, '/'))
                            .forEach(resources::add);
                    }
                } else if (Files.isRegularFile(path)) {
                    try (ZipFile zip = new ZipFile(path.toFile())) {
                        zip.stream()
                            .filter(zipEntry -> !zipEntry.isDirectory())
                            .map(ZipEntry::getName)
                            .forEach(resources::add);
                    }
                }
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return resources;
    }

    private static List<String> moduleResources(String module) throws IOException {
        final FileSystem jrt = FileSystems.getFileSystem(URI.create("jrt:/"));
        final Path root = jrt.getPath("/modules", module);
        try (Stream<Path> files = Files.walk(root)) {
            return files.filter(Files::isRegularFile)
                .map(file -> root.relativize(file).toString())
                .toList();
        }
    }

    private static Pattern globToRegex(String glob) {
        final StringBuilder regex = new StringBuilder();
        for (int i = 0; i < glob.length(); i++) {
            final char c = glob.charAt(i);
            if (c == '*' && i + 1 < glob.length() && glob.charAt(i + 1) == '*') {
                regex.append(".*");
                i++;
            } else if (c == '*') {
                regex.append("[^/]*");
            } else {
                regex.append(Pattern.quote(String.valueOf(c)));
            }
        }
        return Pattern.compile(regex.toString());
    }
}
