package visualization;

import transfer.TransferProtocol;
import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

/** B3: two measured cwnd histories on the same seconds/MSS axes. */
public final class ComparisonPlotter {
    private ComparisonPlotter() {}

    public static void save(CwndHistory reno, CwndHistory tahoe, Path path) throws IOException {
        List<CwndHistory.Sample> a = reno.snapshot();
        List<CwndHistory.Sample> b = tahoe.snapshot();
        if (a.isEmpty() || b.isEmpty()) throw new IOException("Comparison history is missing");
        double maxTime = Math.max(1, Math.max(a.get(a.size()-1).timeMs, b.get(b.size()-1).timeMs));
        double maxWindow = 1;
        for (List<CwndHistory.Sample> series : List.of(a, b))
            for (CwndHistory.Sample s : series) maxWindow = Math.max(maxWindow, s.cwndBytes / TransferProtocol.MSS);
        maxWindow = Math.max(6, Math.ceil(maxWindow / 6) * 6);

        BufferedImage image = new BufferedImage(1100, 620, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        int left = 90, right = 1040, top = 100, bottom = 520;
        Color blue = new Color(32, 90, 160), orange = new Color(189, 89, 15);
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, 1100, 620);
            g.setColor(Color.DARK_GRAY);
            g.setFont(new Font("SansSerif", Font.BOLD, 24));
            g.drawString("TCP Tahoe vs TCP Reno", left, 42);
            g.setFont(new Font("SansSerif", Font.PLAIN, 15));
            g.drawString("Identical file, delay and seeded segment/attempt loss decisions", left, 67);
            for (int i = 0; i <= 6; i++) {
                int y = bottom - (bottom-top)*i/6;
                g.setColor(new Color(226,230,236));
                g.drawLine(left, y, right, y);
                g.setColor(Color.DARK_GRAY);
                g.drawString(String.format(Locale.ROOT,"%.0f",maxWindow*i/6), left-48, y+4);
            }
            for (int i = 0; i <= 5; i++) {
                int x = left + (right-left)*i/5;
                g.setColor(new Color(226,230,236));
                g.drawLine(x, top, x, bottom);
                g.setColor(Color.DARK_GRAY);
                g.drawString(String.format(Locale.ROOT,"%.2f",maxTime*i/5000), x-12, bottom+22);
            }
            g.drawLine(left, top, left, bottom);
            g.drawLine(left, bottom, right, bottom);
            g.drawString("Time (seconds)", 500, bottom+48);
            g.rotate(-Math.PI/2);
            g.drawString("cwnd (MSS)", -355, 22);
            g.rotate(Math.PI/2);
            line(g, a, blue, left, right, top, bottom, maxTime, maxWindow);
            line(g, b, orange, left, right, top, bottom, maxTime, maxWindow);
            g.setColor(blue); g.drawLine(left, 595, left+35, 595);
            g.setColor(Color.DARK_GRAY); g.drawString("Reno", left+45, 600);
            g.setColor(orange); g.drawLine(left+180, 595, left+215, 595);
            g.setColor(Color.DARK_GRAY); g.drawString("Tahoe", left+225, 600);
        } finally { g.dispose(); }
        if (!ImageIO.write(image, "png", path.toFile())) throw new IOException("Unable to save comparison");
    }

    private static void line(Graphics2D g, List<CwndHistory.Sample> samples, Color color,
                             int l, int r, int t, int b, double maxTime, double maxWindow) {
        g.setColor(color);
        g.setStroke(new BasicStroke(2.4f));
        int px = l, py = b;
        boolean first = true;
        for (CwndHistory.Sample s : samples) {
            int x = l + (int)Math.round(s.timeMs/maxTime*(r-l));
            int y = b - (int)Math.round(s.cwndBytes/TransferProtocol.MSS/maxWindow*(b-t));
            if (!first) { g.drawLine(px, py, x, py); g.drawLine(x, py, x, y); }
            first = false;
            px = x;
            py = y;
        }
    }
}
