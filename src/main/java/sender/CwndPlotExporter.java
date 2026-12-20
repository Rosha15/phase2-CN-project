package sender;

import javax.imageio.ImageIO;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

public final class CwndPlotExporter {
    private CwndPlotExporter() {
    }

    public static void writeCsv(Path csvPath, List<RenoState.Sample> samples) throws IOException {
        if (csvPath.getParent() != null) {
            Files.createDirectories(csvPath.getParent());
        }
        try (BufferedWriter out = Files.newBufferedWriter(csvPath, StandardCharsets.UTF_8)) {
            out.write("step,cwnd_segments,ssthresh_segments,phase,event\n");
            for (RenoState.Sample s : samples) {
                out.write(s.step + "," + s.cwndSegments + "," + s.ssthreshSegments
                        + "," + s.phase.name() + "," + s.event + "\n");
            }
        }
    }

    public static void writePng(Path pngPath, List<RenoState.Sample> samples) throws IOException {
        int width = 960;
        int height = 540;
        int padL = 70;
        int padR = 30;
        int padT = 50;
        int padB = 65;

        BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, width, height);

            int plotW = width - padL - padR;
            int plotH = height - padT - padB;

            g.setColor(new Color(235, 238, 242));
            for (int i = 0; i <= 5; i++) {
                int y = padT + (plotH * i) / 5;
                g.drawLine(padL, y, padL + plotW, y);
            }

            g.setColor(Color.DARK_GRAY);
            g.setStroke(new BasicStroke(1.5f));
            g.drawLine(padL, padT, padL, padT + plotH);
            g.drawLine(padL, padT + plotH, padL + plotW, padT + plotH);

            g.setFont(new Font("SansSerif", Font.BOLD, 16));
            g.drawString("TCP Reno Congestion Window (cwnd vs ssthresh)", padL, 30);

            if (samples == null || samples.isEmpty()) {
                return;
            }

            double maxVal = 1.0;
            for (RenoState.Sample s : samples) {
                maxVal = Math.max(maxVal, Math.max(s.cwndSegments, s.ssthreshSegments));
            }
            maxVal *= 1.1;

            int n = samples.size();
            int[] xPts = new int[n];
            int[] cwndPts = new int[n];
            int[] ssthreshPts = new int[n];

            for (int i = 0; i < n; i++) {
                RenoState.Sample s = samples.get(i);
                xPts[i] = n == 1 ? padL : padL + (int) Math.round((i * 1.0 / (n - 1)) * plotW);
                cwndPts[i] = padT + plotH - (int) Math.round((s.cwndSegments / maxVal) * plotH);
                ssthreshPts[i] = padT + plotH - (int) Math.round((s.ssthreshSegments / maxVal) * plotH);
            }

            g.setColor(new Color(217, 119, 6));
            g.setStroke(new BasicStroke(2.0f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND,
                    1.0f, new float[]{6f, 6f}, 0f));
            g.drawPolyline(ssthreshPts.length > 0 ? xPts : new int[0], ssthreshPts, n);

            g.setColor(new Color(37, 99, 235));
            g.setStroke(new BasicStroke(2.5f));
            g.drawPolyline(xPts, cwndPts, n);

            g.setFont(new Font("SansSerif", Font.PLAIN, 12));
            g.setColor(Color.DARK_GRAY);
            g.drawString("0", padL - 20, padT + plotH + 5);
            g.drawString(String.format("%.1f", maxVal), 12, padT + 5);
            g.drawString("Samples: " + n, padL + plotW - 110, padT + plotH + 42);

            g.setColor(new Color(37, 99, 235));
            g.fillRect(padL, height - 28, 18, 6);
            g.setColor(Color.DARK_GRAY);
            g.drawString("cwnd (MSS)", padL + 24, height - 21);

            g.setColor(new Color(217, 119, 6));
            g.fillRect(padL + 120, height - 28, 18, 6);
            g.setColor(Color.DARK_GRAY);
            g.drawString("ssthresh (MSS)", padL + 144, height - 21);
        } finally {
            g.dispose();
        }

        if (pngPath.getParent() != null) {
            Files.createDirectories(pngPath.getParent());
        }
        ImageIO.write(img, "PNG", pngPath.toFile());
    }
}