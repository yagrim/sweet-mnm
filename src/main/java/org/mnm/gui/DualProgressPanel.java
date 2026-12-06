package org.mnm.gui;

import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.SwingUtilities;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.util.Locale;

import org.mnm.events.AssemblyListener;
import org.mnm.events.ClientEventHandler;
import org.mnm.events.DownloadListener;
import org.mnm.events.FilesValidationListener;
import org.mnm.events.RepairFilesListener;

import static org.mnm.gui.Style.SCALE;

/**
 * Shows the progress of the installer in three progress bars.
 * Note: The installer sends its events on a worker thread. This panel moves each update to the
 * Event Dispatch Thread (EDT), in the same sequence as the events. Only the EDT changes the bars.
 */
public class DualProgressPanel extends JPanel
    implements
    FilesValidationListener,
    DownloadListener,
    AssemblyListener,
    RepairFilesListener {

    private final ProgressBarPanel manifest;
    private final FileSizeBar download;
    private final ProgressBarPanel assembly;

    public DualProgressPanel(String labelText1, String labelText2, String labelText3, Color backgroundColor, float uiScaling) {
        this(
            new FileCounterBar(labelText1, new Color(70, 130, 220), backgroundColor, uiScaling),
            new FileSizeBar(labelText2, new Color(130, 105, 200), backgroundColor, uiScaling, 1),
            new FileSizeBar(labelText3, new Color(70, 190, 140), backgroundColor, uiScaling, 2),
            backgroundColor);
    }

    // Test-only constructor. Do not call it from production code.
    DualProgressPanel(ProgressBarPanel manifest, FileSizeBar download, ProgressBarPanel assembly, Color backgroundColor) {
        setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
        setBorder(BorderFactory.createEmptyBorder(16, 16, 16, 16));
        setBackground(backgroundColor);

        this.manifest = manifest;
        this.download = download;
        this.assembly = assembly;

        add(manifest);
        add(download);
        add(assembly);

        ClientEventHandler.getInstance().register(this);
    }

    // Always use invokeLater, also on the EDT. Then the reset and the installer events
    // go into one queue, and the EDT applies them in the sequence that they occur.
    private static void runOnEdt(Runnable update) {
        SwingUtilities.invokeLater(update);
    }

    public void unregister() {
        ClientEventHandler.getInstance().unregister(this);
    }

    public void resetProgress() {
        runOnEdt(() -> {
            manifest.reset();
            download.reset();
            assembly.reset();
        });
    }

    // FilesValidationListener
    @Override
    public void validationStart(int filesCount) {
        runOnEdt(() -> manifest.setMaximum(filesCount));
    }

    @Override
    public void fileValidated() {
        runOnEdt(() -> manifest.increment(1));
    }

    // DownloadListener
    @Override
    public void dataToDownload(long bytes) {
        runOnEdt(() -> download.setMaximum(bytes));
    }

    @Override
    public void dataDownloaded(long bytes, long bytesPerSecond) {
        runOnEdt(() -> download.increment(bytes, bytesPerSecond));
    }

    // RepairFilesListener
    @Override
    public void filesToInstall(int filesCount) {
        runOnEdt(() -> download.setMaximum(Long.valueOf(filesCount)));
    }

    @Override
    public void fileInstalled() {
        runOnEdt(() -> download.increment(1L));
    }

    // AssemblyListener
    @Override
    public void dataToAssemble(long bytes) {
        runOnEdt(() -> assembly.setMaximum(bytes));
    }

    @Override
    public void dataAssembled(long bytes) {
        runOnEdt(() -> assembly.increment(bytes));
    }

    // Call the methods of the bars only on the EDT.
    static abstract class ProgressBarPanel<T> extends JPanel {

        protected final JLabel label;
        protected final JProgressBar bar;
        protected final String labelTitle;

        ProgressBarPanel(String labelText, Color barColor, Color backgroundColor, float uiScaling) {
            this.setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
            this.setBackground(backgroundColor);
            this.setBorder(BorderFactory.createEmptyBorder(SCALE, SCALE, SCALE, SCALE));

            this.labelTitle = labelText;
            this.bar = createProgressBar(barColor, uiScaling);
            this.label = createLabel(labelText);

            this.add(label);
            this.add(bar);
        }

        private static JProgressBar createProgressBar(Color fill, float uiScaling) {
            JProgressBar bar = new JProgressBar(0, 100);
            bar.setValue(0);
            bar.setStringPainted(true);
            bar.setAlignmentX(Component.LEFT_ALIGNMENT);
            bar.setMaximumSize(new Dimension(Integer.MAX_VALUE, Math.round(22 * uiScaling)));
            bar.setForeground(fill);
            return bar;
        }

        private static JLabel createLabel(String text) {
            JLabel label = new JLabel(text);
            label.setAlignmentX(Component.LEFT_ALIGNMENT);
            return label;
        }

        public void reset() {
            bar.setValue(0);
        }

        abstract void setMaximum(T value);

        abstract void increment(T amount);

        public JProgressBar getBar() {
            return bar;
        }

        public JLabel getLabel() {
            return label;
        }
    }

    static class FileCounterBar extends ProgressBarPanel<Integer> {

        FileCounterBar(String labelText, Color barColor, Color backgroundColor, float uiScaling) {
            super(labelText, barColor, backgroundColor, uiScaling);
        }

        @Override
        void setMaximum(Integer value) {
            if (value == 0) {
                bar.setMaximum(100);
                bar.setValue(100);
            } else {
                bar.setMaximum(value);
                bar.setValue(0);
            }
        }

        @Override
        void increment(Integer amount) {
            final int value = bar.getValue() + amount;
            bar.setValue(value);
            label.setText("%s... %s of %s files".formatted(labelTitle, value, bar.getMaximum()));
        }

    }

    static class FileSizeBar extends ProgressBarPanel<Long> {

        private static final long KILOBYTE = 1024;
        private static final long MEGABYTE = 1024 * KILOBYTE;

        long value;
        private long maximum = 100 * MEGABYTE;
        private String speed;
        private final int progressMultiplier;

        FileSizeBar(String labelText, Color barColor, Color backgroundColor, float uiScaling, int progressMultiplier) {
            super(labelText, barColor, backgroundColor, uiScaling);
            this.progressMultiplier = progressMultiplier;
        }

        // The bar uses KB internally, so that files smaller than 1 MB also show progress.
        // The label shows MB.
        @Override
        void setMaximum(Long value) {
            this.maximum = value;
            if (value == 0) {
                bar.setMaximum(100);
                bar.setValue(100);
            } else {
                bar.setMaximum(toKiloBytes(value * progressMultiplier));
                bar.setValue(0);
            }
        }

        @Override
        void increment(Long amount) {
            increment(amount, 0);
        }

        // A speed of 0 keeps the current speed.
        void increment(long amount, long bytesPerSecond) {
            value += amount;
            bar.setValue(toKiloBytes(value));
            if (bytesPerSecond > 0) {
                speed = formatSpeed(bytesPerSecond);
            }
            final String text = "%s... %s of %s %s".formatted(
                labelTitle, toMegaBytes(value) / progressMultiplier, toMegaBytes(maximum), "MB");
            label.setText(speed == null ? text : "%s (%s)".formatted(text, speed));
        }

        static String formatSpeed(long bytesPerSecond) {
            if (bytesPerSecond < MEGABYTE) {
                return "%d KB/s".formatted(bytesPerSecond / KILOBYTE);
            }
            return String.format(Locale.ROOT, "%.1f MB/s", (double) bytesPerSecond / MEGABYTE);
        }

        // Round up, so that a file that is not empty has a size of at least 1 KB.
        private static int toKiloBytes(long bytes) {
            return Math.toIntExact((bytes + KILOBYTE - 1) / KILOBYTE);
        }

        private static long toMegaBytes(long bytes) {
            return bytes / MEGABYTE;
        }

        public void reset() {
            super.reset();
            this.value = 0;
            this.speed = null;
        }

    }

}
