package org.mnm.nativeimage;

import javax.swing.JComboBox;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mnm.nativeimage.ReachabilityMetadataReader.ReflectionMethod;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assumptions.assumeThat;

class ReachabilityMetadataSwingTest {

    private static final String LOAD_ACTION_MAP = "loadActionMap";

    public static class ComboBoxKeyboardActions {

        static void main(String[] args) {
            JComboBox<String> comboBox = new JComboBox<>(new String[]{"a", "b"});
            // Swing loads the keyboard actions with reflection when the action map is used for the first time.
            if (comboBox.getActionMap().get("selectNext") == null) {
                System.exit(1);
            }
        }
    }

    @Test
    void shouldRegisterComboBoxKeyboardActions(@TempDir Path tempDir) throws Exception {
        final Path javaHome = Path.of(System.getProperty("java.home"));
        assumeThat(Files.exists(javaHome.resolve("lib/libnative-image-agent.so"))
            || Files.exists(javaHome.resolve("bin/native-image-agent.dll")))
            .as("the JDK has a native-image-agent")
            .isTrue();

        final Path agentOutput = tempDir.resolve("agent");
        final Process process = new ProcessBuilder(
            javaHome.resolve("bin/java").toString(),
            "-Djava.awt.headless=true",
            "-agentlib:native-image-agent=config-output-dir=" + agentOutput,
            "-cp", System.getProperty("java.class.path"),
            ComboBoxKeyboardActions.class.getName())
            .redirectErrorStream(true)
            .redirectOutput(tempDir.resolve("output.log").toFile())
            .start();
        assertThat(process.waitFor(60, TimeUnit.SECONDS)).isTrue();
        assertThat(process.exitValue())
            .as("child JVM output: %s", Files.readString(tempDir.resolve("output.log")))
            .isZero();

        final List<ReflectionMethod> usedActionLoaders = ReachabilityMetadataReader
            .read(agentOutput.resolve("reachability-metadata.json"))
            .reflectionMethods().stream()
            .filter(method -> method.name().equals(LOAD_ACTION_MAP))
            .toList();
        assertThat(usedActionLoaders)
            .extracting(ReflectionMethod::type)
            .contains("javax.swing.plaf.basic.BasicComboBoxUI");
        assertThat(ReachabilityMetadataReader.read(ReachabilityMetadataReader.PROJECT_METADATA).reflectionMethods())
            .containsAll(usedActionLoaders);
    }
}
