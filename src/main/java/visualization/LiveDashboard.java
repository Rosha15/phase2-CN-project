package visualization;

import sender.TransferStatistics;
import transfer.TransferProtocol;

import javax.imageio.ImageIO;
import javax.swing.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** B4: a live Swing view. UDP work stays on the sender thread; the UI is read-only. */
public final class LiveDashboard implements TransferMonitor, AutoCloseable {
    private static final Color BLUE = new Color(32, 90, 160);
    private static final Color ORANGE = new Color(189, 89, 15);
    private static final Color GREEN = new Color(33, 135, 95);

    private static final class Sample {
        final double seconds, cwnd, threshold, throughput;
        Sample(double seconds, double cwnd, double threshold, double throughput) {
            this.seconds = seconds;
            this.cwnd = cwnd;
            this.threshold = threshold;
            this.throughput = throughput;
        }
    }

    private final List<Sample> samples = new ArrayList<>();
    private final ScheduledExecutorService sampler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "dashboard-sampler");
        thread.setDaemon(true);
        return thread;
    });
    private TransferStatistics stats;
    private double cwnd, threshold;
    private long started;
    private String label = "Waiting for transfer";
    private boolean enabled, active;
    private volatile JFrame frame;
    private volatile JPanel panel;

    public LiveDashboard() {
        sampler.scheduleAtFixedRate(this::tick, 0, 100, TimeUnit.MILLISECONDS);
    }

    public synchronized boolean isActive() { return active; }
    public synchronized boolean isEnabled() { return enabled; }
    public synchronized int sampleCount() { return samples.size(); }

    public void enable() {
        synchronized (this) { enabled = true; }
        if (!GraphicsEnvironment.isHeadless()) SwingUtilities.invokeLater(() -> {
            if (!isEnabled()) return;
            if (frame == null || !frame.isDisplayable()) {
                frame = new JFrame("Mini-TCP Live Dashboard");
                frame.setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);
                panel = new JPanel() {
                    @Override protected void paintComponent(Graphics g) {
                        super.paintComponent(g);
                        draw((Graphics2D)g, getWidth(), getHeight());
                    }
                };
                panel.setPreferredSize(new Dimension(950, 590));
                frame.setContentPane(panel);
                frame.pack();
                frame.setLocationByPlatform(true);
            }
            frame.setVisible(true);
        });
    }

    public void disable() {
        synchronized (this) { enabled = false; active = false; }
        if (frame != null) SwingUtilities.invokeLater(() -> {
            if (frame != null) frame.dispose();
        });
    }

    @Override public synchronized void start(String label, TransferStatistics stats) {
        if (!enabled) return;
        this.label = label;
        this.stats = stats;
        this.cwnd = 0;
        this.threshold = 0;
        this.started = System.nanoTime();
        samples.clear();
        active = true;
        capture();
    }

    @Override public synchronized void window(double cwndBytes, double ssthreshBytes) {
        if (!active) return;
        cwnd = cwndBytes / TransferProtocol.MSS;
        threshold = ssthreshBytes / TransferProtocol.MSS;
        double time = (System.nanoTime() - started) / 1e9;
        if (samples.isEmpty() || time - samples.get(samples.size()-1).seconds >= 0.05) capture();
    }

    @Override public synchronized void end() {
        if (active) capture();
        active = false;
    }

    private void tick() {
        synchronized (this) { if (active) capture(); }
        JPanel current = panel;
        if (current != null) SwingUtilities.invokeLater(current::repaint);
    }

    private void capture() {
        if (stats == null) return;
        samples.add(new Sample((System.nanoTime() - started) / 1e9, cwnd, threshold, stats.liveThroughputKiB()));
        // At most 6000 recent updates (ten minutes at the normal sampling interval).
        if (samples.size() > 6000) samples.remove(0);
    }

    public void saveSnapshot(Path path) throws IOException {
        BufferedImage image = new BufferedImage(950, 590, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        try { draw(g, image.getWidth(), image.getHeight()); }
        finally { g.dispose(); }
        if (!ImageIO.write(image, "png", path.toFile())) throw new IOException("Unable to save dashboard");
    }

    private void draw(Graphics2D original, int width, int height) {
        List<Sample> points;
        String heading;
        boolean running;
        synchronized (this) {
            points = new ArrayList<>(samples);
            heading = label;
            running = active;
        }
        Graphics2D g = (Graphics2D)original.create();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, width, height);
            g.setColor(new Color(24, 35, 51));
            g.setFont(new Font("SansSerif", Font.BOLD, 23));
            g.drawString("Mini-TCP | Live Dashboard", 30, 34);
            g.setFont(new Font("SansSerif", Font.PLAIN, 14));
            g.drawString(heading + (running ? "  |  Transferring" : "  |  Idle / completed"), 30, 56);
            if (points.isEmpty()) {
                g.drawString("Run send ... gbn to start plotting measured data.", 30, 95);
                return;
            }
            Sample latest = points.get(points.size() - 1);
            g.drawString(String.format(java.util.Locale.ROOT,
                    "cwnd: %.2f MSS     ssthresh: %.2f MSS     Throughput: %.2f KiB/s",
                    latest.cwnd, latest.threshold, latest.throughput), 30, 82);
            int mid = (height + 90) / 2;
            chart(g, points, 82, width - 35, 125, mid - 42, true);
            chart(g, points, 82, width - 35, mid + 22, height - 46, false);
        } finally { g.dispose(); }
    }

    private void chart(Graphics2D g, List<Sample> points, int left, int right,
                       int top, int bottom, boolean windows) {
        double maxY = 1;
        double minX = points.get(0).seconds;
        double maxX = Math.max(minX + 0.1, points.get(points.size()-1).seconds);
        for (Sample s : points) maxY = Math.max(maxY, windows ? Math.max(s.cwnd, s.threshold) : s.throughput);
        g.setFont(new Font("SansSerif", Font.PLAIN, 13));
        g.setColor(Color.DARK_GRAY);
        g.drawString(windows ? "cwnd (blue) / ssthresh (orange), MSS" : "Throughput (green), KiB/s", left, top - 10);
        for (int i = 0; i <= 4; i++) {
            int y = bottom - (bottom-top)*i/4;
            g.setColor(new Color(230, 233, 239));
            g.drawLine(left, y, right, y);
            g.setColor(Color.DARK_GRAY);
            g.drawString(String.format(java.util.Locale.ROOT,"%.1f",maxY*i/4), 12, y+4);
        }
        g.drawLine(left, top, left, bottom);
        g.drawLine(left, bottom, right, bottom);
        g.drawString(String.format(java.util.Locale.ROOT,"%.2f s", minX), left, bottom+20);
        g.drawString(String.format(java.util.Locale.ROOT,"%.2f s", maxX), right-65, bottom+20);
        drawLine(g, points, left, right, top, bottom, minX, maxX, maxY, windows ? 0 : 2);
        if (windows) drawLine(g, points, left, right, top, bottom, minX, maxX, maxY, 1);
    }

    private void drawLine(Graphics2D g, List<Sample> points, int left, int right, int top,
                          int bottom, double minX, double maxX, double maxY, int series) {
        g.setColor(series == 0 ? BLUE : series == 1 ? ORANGE : GREEN);
        g.setStroke(new BasicStroke(2));
        int px = left, py = bottom;
        boolean first = true;
        for (Sample s : points) {
            double value = series == 0 ? s.cwnd : series == 1 ? s.threshold : s.throughput;
            int x = left + (int)((s.seconds-minX)/(maxX-minX)*(right-left));
            int y = bottom - (int)(value/maxY*(bottom-top));
            if (!first) g.drawLine(px, py, x, y);
            else g.fillOval(x-2, y-2, 4, 4);
            first = false;
            px = x;
            py = y;
        }
    }

    @Override public void close() {
        disable();
        sampler.shutdownNow();
    }
}
