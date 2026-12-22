package visualization;

import sender.GbnTransferResult;
import transfer.TransferProtocol;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

public final class TransferReportExporter {
    private TransferReportExporter() {}

    public static void writeCsv(Path target, CwndHistory history) throws IOException {
        if (target.getParent() != null) {
            Files.createDirectories(target.getParent());
        }
        List<CwndHistory.Sample> samples = history.snapshot();
        try (BufferedWriter out = Files.newBufferedWriter(target, StandardCharsets.UTF_8)) {
            out.write("time_ms,cwnd_bytes,cwnd_mss,ssthresh_bytes,ssthresh_mss,event\n");
            for (CwndHistory.Sample s : samples) {
                double cwndMss = s.cwndBytes / TransferProtocol.MSS;
                double ssthreshMss = s.ssthreshBytes / TransferProtocol.MSS;
                out.write(String.format(Locale.ROOT, "%.3f,%.2f,%.4f,%.2f,%.4f,%s%n",
                        s.timeMs, s.cwndBytes, cwndMss, s.ssthreshBytes, ssthreshMss, s.event.name()));
            }
        }
    }

    public static void writeSummary(Path target, Path sourceFile, String scenarioName,
                                    double loss, double corrupt, int delayMs, double reorder,
                                    GbnTransferResult result) throws IOException {
        if (target.getParent() != null) {
            Files.createDirectories(target.getParent());
        }
        long fileSize = Files.size(sourceFile);
        double throughputKbps = result.elapsedMs > 0
                ? (result.report.bytes * 8.0) / result.elapsedMs
                : 0.0;
        boolean integrityOk = result.matches(sourceFile);

        String content = String.format(Locale.ROOT,
                "scenario=%s%n" +
                        "file=%s%n" +
                        "size_bytes=%d%n" +
                        "channel_loss=%.4f%n" +
                        "channel_corrupt=%.4f%n" +
                        "channel_delay_ms=%d%n" +
                        "channel_reorder=%.4f%n" +
                        "received_bytes=%d%n" +
                        "integrity=%s%n" +
                        "sha256=%s%n" +
                        "packets_sent=%d%n" +
                        "retransmissions=%d%n" +
                        "timeouts=%d%n" +
                        "fast_retransmits=%d%n" +
                        "max_in_flight=%d%n" +
                        "elapsed_ms=%d%n" +
                        "throughput_kbps=%.2f%n",
                scenarioName,
                sourceFile.getFileName(),
                fileSize,
                loss,
                corrupt,
                delayMs,
                reorder,
                result.report.bytes,
                integrityOk ? "MATCH" : "MISMATCH",
                result.report.hashHex(),
                result.packetsSent,
                result.retransmissions,
                result.timeouts,
                result.fastRetransmits,
                result.maxInFlight,
                result.elapsedMs,
                throughputKbps
        );
        Files.writeString(target, content, StandardCharsets.UTF_8);
    }
}