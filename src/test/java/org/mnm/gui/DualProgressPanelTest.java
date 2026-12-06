package org.mnm.gui;

import javax.swing.JLabel;
import javax.swing.JProgressBar;
import javax.swing.SwingUtilities;
import java.awt.Color;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import org.mnm.events.ClientEventHandler;
import org.mnm.gui.DualProgressPanel.FileCounterBar;
import org.mnm.gui.DualProgressPanel.FileSizeBar;
import org.mnm.gui.DualProgressPanel.ProgressBarPanel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;

class DualProgressPanelTest {

    private ProgressBarPanel validationBar;
    private FileSizeBar downloadBar;
    private ProgressBarPanel assemblyBar;

    private DualProgressPanel panel;

    @BeforeEach
    void setUp() {
        final Color color = new Color(229, 145, 75);
        validationBar = mockFileCounterBar(1);
        downloadBar = mockFileSizeBar(2, 1);
        assemblyBar = mockFileSizeBar(3, 2);
        panel = new DualProgressPanel(validationBar, downloadBar, assemblyBar, color);
        assertThat(panel).isNotNull();

        ClientEventHandler.getInstance().clear();
    }

    @Test
    void shouldProcessFileValidation() throws Exception {
        panel.validationStart(42);
        waitForEdt();

        verify(validationBar, Mockito.times(1)).setMaximum(Mockito.eq(42));
        verifyNoInteractions(downloadBar, assemblyBar);

        panel.fileValidated();
        waitForEdt();
        verify(validationBar, Mockito.times(1)).increment(1);
        verifyNoInteractions(downloadBar, assemblyBar);
    }

    @Test
    void shouldProcessChunkDownload() throws Exception {
        panel.dataToDownload(123);
        waitForEdt();

        verify(downloadBar, Mockito.times(1)).setMaximum(Mockito.eq(123L));
        verifyNoInteractions(validationBar, assemblyBar);

        panel.dataDownloaded(123L, 0L);
        panel.dataDownloaded(321L, 2048L);
        waitForEdt();
        verify(downloadBar, Mockito.times(1)).increment(123L, 0L);
        verify(downloadBar, Mockito.times(1)).increment(321L, 2048L);
        verifyNoInteractions(validationBar, assemblyBar);
    }

    @Test
    void shouldProcessFileInstallation() throws Exception {
        panel.dataToAssemble(4242);
        waitForEdt();

        verify(assemblyBar, Mockito.times(1)).setMaximum(Mockito.eq(4242L));
        verifyNoInteractions(validationBar, downloadBar);

        panel.dataAssembled(42);
        panel.dataAssembled(24);
        panel.dataAssembled(21);
        panel.dataAssembled(12);
        waitForEdt();
        verify(assemblyBar, Mockito.times(1)).increment(42L);
        verify(assemblyBar, Mockito.times(1)).increment(24L);
        verify(assemblyBar, Mockito.times(1)).increment(21L);
        verify(assemblyBar, Mockito.times(1)).increment(12L);
        verifyNoInteractions(validationBar, downloadBar);
    }

    @Test
    void shouldUpdateBarsAndLabelsOnlyOnEdt() throws Exception {
        final List<Boolean> changedOnEdt = new CopyOnWriteArrayList<>();
        for (ProgressBarPanel bar : List.of(validationBar, downloadBar, assemblyBar)) {
            bar.getBar().addChangeListener(e -> changedOnEdt.add(SwingUtilities.isEventDispatchThread()));
            bar.getLabel().addPropertyChangeListener("text", e -> changedOnEdt.add(SwingUtilities.isEventDispatchThread()));
        }

        final Thread worker = new Thread(() -> {
            panel.validationStart(2);
            panel.fileValidated();
            panel.fileValidated();
            panel.dataToDownload(4L * 1024 * 1024);
            panel.dataDownloaded(1024L * 1024, 2L * 1024 * 1024);
            panel.dataToAssemble(2L * 1024 * 1024);
            panel.dataAssembled(1024L * 1024);
        });
        worker.start();
        worker.join();
        waitForEdt();

        assertThat(changedOnEdt).isNotEmpty().containsOnly(true);
        SwingUtilities.invokeAndWait(() -> {
            assertBar(validationBar, 2, 2, "Bar 1... 2 of 2 files");
            assertBar(downloadBar, 4096, 1024, "Bar 2... 1 of 4 MB (2.0 MB/s)");
            assertBar(assemblyBar, 4096, 1024, "Bar 3... 0 of 2 MB");
        });
    }

    @Test
    void shouldApplyResetAndUpdatesInSequence() throws Exception {
        panel.dataToDownload(4L * 1024 * 1024);
        panel.dataDownloaded(2L * 1024 * 1024, 1024L * 1024);
        panel.resetProgress();
        panel.dataToDownload(8L * 1024 * 1024);
        panel.dataDownloaded(1024L * 1024, 0L);
        waitForEdt();

        SwingUtilities.invokeAndWait(() ->
            assertBar(downloadBar, 8192, 1024, "Bar 2... 1 of 8 MB"));
    }

    @Test
    void shouldResetAfterUpdatesThatComeBefore() throws Exception {
        panel.validationStart(5);
        panel.fileValidated();
        panel.resetProgress();
        waitForEdt();

        SwingUtilities.invokeAndWait(() -> {
            assertThat(validationBar.getBar().getValue()).isZero();
            assertThat(downloadBar.getBar().getValue()).isZero();
            assertThat(assemblyBar.getBar().getValue()).isZero();
        });
    }

    @Test
    void shouldNotUpdateBarsAfterUnregister() throws Exception {
        final ProgressBarPanel manifest = mockFileCounterBar(1);
        final FileSizeBar download = mockFileSizeBar(2, 1);
        final ProgressBarPanel assembly = mockFileSizeBar(3, 2);
        final DualProgressPanel registered = new DualProgressPanel(manifest, download, assembly, Color.GREEN);

        registered.unregister();
        final ClientEventHandler eventHandler = ClientEventHandler.getInstance();
        eventHandler.validationStart(5);
        eventHandler.dataToDownload(1024L);
        eventHandler.dataToAssemble(2048L);
        waitForEdt();

        verifyNoInteractions(manifest, download, assembly);
    }

    @Test
    void shouldUpdateBarsFromEventHandlerWhenRegistered() throws Exception {
        final ProgressBarPanel manifest = mockFileCounterBar(1);
        final FileSizeBar download = mockFileSizeBar(2, 1);
        final ProgressBarPanel assembly = mockFileSizeBar(3, 2);
        new DualProgressPanel(manifest, download, assembly, Color.GREEN);

        ClientEventHandler.getInstance().validationStart(5);
        waitForEdt();

        verify(manifest, Mockito.times(1)).setMaximum(Mockito.eq(5));
    }

    private static void waitForEdt() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
        });
    }

    private static void assertBar(ProgressBarPanel panel, int maximum, int value, String text) {
        final JProgressBar bar = panel.getBar();
        final JLabel label = panel.getLabel();
        assertThat(bar.getMaximum()).isEqualTo(maximum);
        assertThat(bar.getValue()).isEqualTo(value);
        assertThat(label.getText()).isEqualTo(text);
    }

    private static ProgressBarPanel mockFileCounterBar(int id) {
        var bar = new FileCounterBar("Bar " + id, Color.GREEN, Color.GREEN, 1f);
        return Mockito.spy(bar);
    }

    private static FileSizeBar mockFileSizeBar(int id, int progressMultiplier) {
        var bar = new FileSizeBar("Bar " + id, Color.GREEN, Color.GREEN, 1f, progressMultiplier);
        return Mockito.spy(bar);
    }

    private void verifyNoInteractions(ProgressBarPanel... bars) {
        for (ProgressBarPanel bar : bars) {
            verify(bar, Mockito.times(0)).setMaximum(Mockito.any());
            verify(bar, Mockito.times(0)).increment(Mockito.any());
        }
    }
}
