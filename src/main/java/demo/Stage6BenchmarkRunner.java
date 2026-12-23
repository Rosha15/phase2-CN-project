package demo;

import channel.ChannelSimulator;
import congestion.CongestionController;
import congestion.RenoStateAdapter;
import sender.RenoState;
import sender.RttEstimator;
import sender.RttEstimatorAdapter;
import receiver.MiniTcpReceiver;
import sender.GbnRto;
import sender.GbnSender;
import sender.GbnTransferResult;
import sender.MiniTcpSender;
import visualization.CwndPlotter;
import visualization.TransferReportExporter;

import java.net.DatagramSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Locale;

public final class Stage6BenchmarkRunner {
    private record Scenario(String name, double loss, double corrupt, int delayMs, double reorder) {}

    private Stage6BenchmarkRunner() {}

    public static void main(String[] args) throws Exception {
        Path file = args.length > 0 ? Paths.get(args[0]) : Paths.get("sample.bin");
        Path outRoot = args.length > 1 ? Paths.get(args[1]) : Paths.get("stage6_artifacts");
        if (!Files.isRegularFile(file) || !Files.isReadable(file)) {
            throw new IllegalArgumentException("Unreadable input file: " + file);
        }

        List<Scenario> scenarios = List.of(
                new Scenario("clean", 0.0, 0.0, 0, 0.0),
                new Scenario("delay_only", 0.0, 0.0, 25, 0.0),
                new Scenario("loss_light", 0.05, 0.0, 10, 0.0),
                new Scenario("corrupt_light", 0.0, 0.05, 10, 0.0),
                new Scenario("reorder_heavy", 0.02, 0.01, 15, 0.30),
                new Scenario("stress_mix", 0.10, 0.05, 20, 0.20)
        );

        Files.createDirectories(outRoot);
        int allPassed = 0;

        for (Scenario s : scenarios) {
            int port = findFreeUdpPort();
            Path recvDir = outRoot.resolve("recv_" + s.name);
            Files.createDirectories(recvDir);

            ChannelSimulator rxChannel = new ChannelSimulator(0, 0, 0, 42L);
            MiniTcpReceiver receiver = new MiniTcpReceiver(port, rxChannel, recvDir);
            Thread rxThread = new Thread(() -> {
                try {
                    receiver.serveForever();
                } catch (Exception ignored) {
                }
            }, "stage6-rx-" + s.name);
            rxThread.setDaemon(true);
            rxThread.start();
            waitUntilBound(receiver);

            ChannelSimulator txChannel = new ChannelSimulator(1, s.delayMs, s.reorder, s.loss, s.corrupt, 101L);
            int timeoutMs = Math.max(500, 2 * s.delayMs + 500);
            MiniTcpSender transport = new MiniTcpSender("127.0.0.1", port, txChannel, 6, timeoutMs);
            CongestionController reno = new RenoStateAdapter(new RenoState(1.0,16.0));
            GbnRto rto = new RttEstimatorAdapter(new RttEstimator(),s.delayMs);

            GbnTransferResult result;
            try { result = new GbnSender(transport, reno, rto).send(file, s.delayMs); }
            finally { transport.abort(); receiver.stop(); rxThread.join(2000); }

            Path scenarioDir = outRoot.resolve(s.name);
            Files.createDirectories(scenarioDir);
            CwndPlotter.save(result.history, scenarioDir.resolve("cwnd_" + s.name + ".png"));
            TransferReportExporter.writeCsv(scenarioDir.resolve("cwnd_" + s.name + ".csv"), result.history);
            TransferReportExporter.writeSummary(
                    scenarioDir.resolve("summary_" + s.name + ".txt"),
                    file, s.name, s.loss, s.corrupt, s.delayMs, s.reorder, result, transport.getStatistics(), rto
            );

            boolean match = result.matches(file);
            if (match) allPassed++;

            System.out.printf(Locale.ROOT,
                    "[%-14s] integrity=%-8s pkts=%4d rtx=%3d to=%2d fastRtx=%2d elapsed=%6d ms%n",
                    s.name, match ? "MATCH" : "MISMATCH",
                    result.packetsSent, result.retransmissions, result.timeouts,
                    result.fastRetransmits, result.elapsedMs);
        }

        System.out.println("Stage 6 summary: " + allPassed + "/" + scenarios.size() + " scenarios MATCH");
    }

    private static int findFreeUdpPort() throws Exception {
        try (DatagramSocket ds = new DatagramSocket(0)) {
            return ds.getLocalPort();
        }
    }

    private static void waitUntilBound(MiniTcpReceiver receiver) throws InterruptedException {
        long deadline = System.nanoTime() + 3_000_000_000L;
        while (receiver.getBoundPort() <= 0 && System.nanoTime() < deadline) {
            Thread.sleep(20);
        }
    }
}