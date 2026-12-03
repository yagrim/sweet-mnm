package org.mnm;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mnm.TestUtils.classpathFile;

class ReachabilityMetadataForeignTest {

    private static final Path METADATA = Path.of("src/main/resources/META-INF/native-image/reachability-metadata.json");

    public static class ZstdDecompress {

        public static void main(String[] args) throws IOException {
            byte[] source = Files.readAllBytes(Path.of(args[0]));
            byte[] destination = new byte[Integer.parseInt(args[1])];
            com.github.luben.zstd.Zstd.decompress(destination, source);
        }
    }

    @Test
    void shouldRegisterZstdDowncalls(@TempDir Path tempDir) throws Exception {
        final Path javaHome = Path.of(System.getProperty("java.home"));
        assumeTrue(Files.exists(javaHome.resolve("lib/libnative-image-agent.so"))
                || Files.exists(javaHome.resolve("bin/native-image-agent.dll")),
            "the JDK has no native-image-agent");

        final Path agentOutput = tempDir.resolve("agent");
        final Process process = new ProcessBuilder(
            javaHome.resolve("bin/java").toString(),
            "--enable-native-access=ALL-UNNAMED",
            "-agentlib:native-image-agent=config-output-dir=" + agentOutput,
            "-cp", System.getProperty("java.class.path"),
            ZstdDecompress.class.getName(),
            classpathFile("test-file-1.zst").toString(),
            "70")
            .redirectErrorStream(true)
            .redirectOutput(tempDir.resolve("output.log").toFile())
            .start();
        assertThat(process.waitFor(60, TimeUnit.SECONDS)).isTrue();
        assertThat(process.exitValue())
            .as("child JVM output: %s", Files.readString(tempDir.resolve("output.log")))
            .isZero();

        final List<JsonElement> usedDowncalls = downcalls(agentOutput.resolve("reachability-metadata.json"));
        assertThat(usedDowncalls).isNotEmpty();
        assertThat(downcalls(METADATA)).containsAll(usedDowncalls);
    }

    private static List<JsonElement> downcalls(Path metadata) throws IOException {
        try (Reader reader = Files.newBufferedReader(metadata)) {
            return JsonParser.parseReader(reader).getAsJsonObject()
                .getAsJsonObject("foreign")
                .getAsJsonArray("downcalls")
                .asList();
        }
    }
}
