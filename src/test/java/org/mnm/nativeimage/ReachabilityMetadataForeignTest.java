package org.mnm.nativeimage;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mnm.nativeimage.ReachabilityMetadataReader.Downcall;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mnm.TestUtils.classpathFile;

class ReachabilityMetadataForeignTest {

    public static class ZstdDecompress {

        static void main(String[] args) throws IOException {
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

        final List<Downcall> usedDowncalls = ReachabilityMetadataReader
            .read(agentOutput.resolve("reachability-metadata.json"))
            .downcalls();
        assertThat(usedDowncalls).isNotEmpty();
        assertThat(ReachabilityMetadataReader.read(ReachabilityMetadataReader.PROJECT_METADATA).downcalls())
            .containsAll(usedDowncalls);
    }
}
