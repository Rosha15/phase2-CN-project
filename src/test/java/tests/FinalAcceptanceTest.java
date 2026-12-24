package tests;

import channel.ChannelSimulator;
import channel.LossCorruptionSimulator;
import cli.*;
import congestion.TahoeController;
import conn.ReceiverHandshake;
import packet.Flags;
import packet.MiniTcpPacket;
import receiver.FileReceiver;
import receiver.MiniTcpReceiver;
import sender.*;
import transfer.TransferProtocol;
import visualization.*;

import javax.imageio.ImageIO;
import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

/** End-to-end acceptance tests using actual UDP sockets and the project sample file.
 * No external test framework is needed. A failed assertion exits with a nonzero code. */
public final class FinalAcceptanceTest {
    private static Path temp, source, output;
    private static int mandatoryPassed, bonusPassed, extraPassed;
    private static final long SEED = 71L;

    private static void require(boolean condition, String reason) {
        if (!condition) throw new AssertionError(reason);
    }

    private static void pass(String group, String name) {
        if (group.equals("T")) mandatoryPassed++;
        else if (group.equals("B")) bonusPassed++;
        else extraPassed++;
        System.out.println("[PASS " + group + "] " + name);
    }

    private static class Session implements AutoCloseable {
        final MiniTcpReceiver receiver;
        final Path directory;
        final Thread thread;
        final AtomicReference<Throwable> error = new AtomicReference<>();

        Session(String name) throws Exception { this(name, 65535, 0); }

        Session(String name, int capacity, int readDelay) throws Exception {
            directory = temp.resolve(name);
            receiver = new MiniTcpReceiver(0, new ChannelSimulator(0, 0, 0, SEED),
                    directory, capacity, readDelay);
            thread = new Thread(() -> {
                try { receiver.serveForever(); }
                catch (Throwable ex) { error.set(ex); }
            }, "test-receiver-" + name);
            thread.start();
            long until = System.nanoTime() + 3_000_000_000L;
            while (receiver.getBoundPort() <= 0 && System.nanoTime() < until) Thread.sleep(5);
            require(receiver.getBoundPort() > 0, "Receiver failed to bind");
        }

        TransferRunner runner() {
            return new TransferRunner("127.0.0.1", receiver.getBoundPort(), 5, null, SEED);
        }

        @Override public void close() throws Exception {
            receiver.stop();
            thread.join(4000);
            require(!thread.isAlive() && error.get() == null, "Receiver did not shut down cleanly: " + error.get());
        }
    }

    private static String command(Path file, String settings) {
        return "send \"" + file.toAbsolutePath() + "\" " + settings;
    }

    private static SendCommand parse(Path file, String settings) throws Exception {
        return CommandParser.parse(command(file, settings)).send;
    }

    private static TransferResult send(Session session, Path file, String settings) throws Exception {
        System.out.println("\nEnter command: " + command(file, settings));
        TransferResult result = session.runner().run(parse(file, settings));
        result.print(System.out);
        return result;
    }

    private static void match(Session session, Path file, TransferResult result) throws Exception {
        require(result.status == TransferResult.Status.OK && "MATCH".equals(result.integrity),
                "Transfer failed: " + result.detail);
        Path received = session.directory.resolve("recv_" + file.getFileName());
        require(Files.exists(received) && Files.size(file) == Files.size(received)
                && Arrays.equals(TransferProtocol.sha256(file), TransferProtocol.sha256(received)), "Actual file hash mismatch");
        require(result.completionSeconds > 0 && Double.isFinite(result.throughputKiB)
                && Double.isFinite(result.goodputKiB), "Missing actual transmission rates");
        require(Math.abs(result.goodputKiB - result.receivedBytes / 1024.0 / result.completionSeconds) < 1e-8,
                "Incorrect goodput calculation");
        require(session.receiver.getConnectionState() == ReceiverHandshake.State.LISTEN,
                "Receiver must be ready for the next transfer");
    }

    private static String console(TransferRunner runner, String commands, Path plot) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (Scanner input = new Scanner(commands); PrintStream out = new PrintStream(bytes)) {
            new SenderConsole(runner, plot).run(input, out);
        }
        String text = bytes.toString(java.nio.charset.StandardCharsets.UTF_8);
        System.out.print(text);
        return text;
    }

    public static void main(String[] args) throws Exception {
        source = Paths.get("sample.bin").toAbsolutePath();
        output = args.length == 0 ? Paths.get(".").toAbsolutePath() : Paths.get(args[0]).toAbsolutePath();
        Files.createDirectories(output);
        require(Files.size(source) == 512000, "The original 512000-byte sample.bin is required");
        temp = Files.createTempDirectory("minitcp-final-tests-");
        try {
            mandatory();
            bonus();
            extras();
            System.out.printf(Locale.ROOT, "%nFINAL RESULT: %d/10 required, %d/4 bonus, %d extra regression checks PASS%n",
                    mandatoryPassed, bonusPassed, extraPassed);
            require(mandatoryPassed == 10 && bonusPassed == 4 && extraPassed == 5, "Incomplete test matrix");
        } finally {
            try (var paths = Files.walk(temp)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toArray(Path[]::new)) Files.deleteIfExists(path);
            }
        }
    }

    private static void mandatory() throws Exception {
        try (Session session = new Session("T1")) {
            TransferResult r = send(session, source, "raw 0.1 0 0 0");
            require(r.status == TransferResult.Status.OK && "MISMATCH".equals(r.integrity)
                    && r.packets == 512 && r.retransmissions == 0 && r.receivedBytes < 512000,
                    "T1 requires loss without a retransmission");
            pass("T", "T1 raw loss, MISMATCH and no retransmission");
        }
        try (Session session = new Session("T2")) {
            TransferResult r = send(session, source, "gbn 0 0 0 0");
            match(session, source, r);
            require(r.packets == 512 && r.retransmissions == 0 && r.timeouts == 0, "T2 clean counts");
            require(r.history.snapshot().stream().anyMatch(x -> x.cwndBytes > 16000), "Slow Start / CA not reached");
            pass("T", "T2 clean GBN, handshake and FIN");
        }
        try (Session session = new Session("T3")) {
            TransferResult r = send(session, source, "stop_and_wait 0.1 0 10 0");
            match(session, source, r);
            require(r.retransmissions > 0 && r.timeouts > 0 && r.estRttMs > 0, "T3 retry/RTT");
            pass("T", "T3 Stop-and-Wait recovers dropped segments");
        }
        try (Session session = new Session("T4")) {
            TransferResult r = send(session, source, "stop_and_wait 0 0.1 10 0");
            match(session, source, r);
            require(r.retransmissions > 0 && r.timeouts > 0, "T4 corrupted packets not retried");
            pass("T", "T4 Stop-and-Wait recovers corrupted segments");
        }
        try (Session session = new Session("T5")) {
            TransferResult r = send(session, source, "gbn 0.05 0 20 0");
            match(session, source, r);
            require(r.retransmissions > 0, "T5 did not exercise loss");
            pass("T", "T5 pipelined GBN with delay and loss");
        }
        try (Session session = new Session("T6")) {
            TransferResult r = send(session, source, "gbn 0 0 10 0.1");
            match(session, source, r);
            require(r.retransmissions > 0, "T6 did not exercise reordering");
            pass("T", "T6 GBN reordering/cumulative ACK");
        }
        try (Session session = new Session("T7T8")) {
            TransferResult r = send(session, source, "gbn 0.05 0 15 0");
            match(session, source, r);
            require(r.fastRetransmits > 0 && r.timeouts > 0, "T7/T8 require fast retransmit and timeout");
            pass("T", "T7 three duplicate ACKs trigger Fast Retransmit");
            verifyRenoHistory(r.history);
            CwndPlotter.save(r.history, output.resolve("cwnd_plot.png"));
            require(ImageIO.read(output.resolve("cwnd_plot.png").toFile()) != null, "T8 invalid PNG");
            pass("T", "T8 real cwnd/ssthresh plot and Reno transitions");
        }
        int port;
        try (DatagramSocket probe = new DatagramSocket(0)) { port = probe.getLocalPort(); }
        String off = console(new TransferRunner("127.0.0.1", port, 5, 500, SEED),
                command(source, "gbn 0 0 0 0") + "\nsend missing.bin gbn 0 0 0 0\nexit\n",
                output.resolve("cwnd_plot.png"));
        require(off.contains("Status: CONNECTION_ERROR") && off.contains("Timeouts: 5"), "T9 bounded offline retry");
        pass("T", "T9 receiver offline reports CONNECTION_ERROR with five attempts");
        require(off.contains("Status: INVALID_INPUT") && off.contains("File: missing.bin") && off.contains("Bye."), "T10 CLI recovery");
        pass("T", "T10 missing input and clean exit");
    }

    private static void verifyRenoHistory(CwndHistory history) {
        List<CwndHistory.Sample> samples = history.snapshot();
        require(samples.get(0).cwndBytes == 1000 && samples.get(0).ssthreshBytes == 16000, "Initial Reno windows");
        boolean sawFast = false, sawTimeout = false, sawRecoveryExit = false;
        CwndHistory.Sample previous = samples.get(0);
        boolean recovering = false;
        for (CwndHistory.Sample s : samples) {
            if (s.event == CwndHistory.Event.FAST_RTX) {
                double threshold = Math.max(1000, Math.floor(previous.cwndBytes / 2));
                require(Math.abs(s.ssthreshBytes - threshold) < 0.00001 && Math.abs(s.cwndBytes - (threshold + 3000)) < 0.00001, "Incorrect Fast Recovery");
                recovering = true;
                sawFast = true;
            } else if (s.event == CwndHistory.Event.TIMEOUT) {
                require(s.cwndBytes == 1000 && Math.abs(s.ssthreshBytes - Math.max(1000, Math.floor(previous.cwndBytes / 2))) < 0.00001, "Timeout did not reset cwnd");
                recovering = false;
                sawTimeout = true;
            } else if (s.event == CwndHistory.Event.NEW_ACK && recovering) {
                require(s.cwndBytes == s.ssthreshBytes, "New ACK must exit recovery");
                recovering = false;
                sawRecoveryExit = true;
            }
            previous = s;
        }
        require(sawFast && sawTimeout && sawRecoveryExit, "Incomplete Reno plot events");
    }

    private static Path subset(String name, int size) throws IOException {
        Path p = temp.resolve(name);
        Files.write(p, Arrays.copyOf(Files.readAllBytes(source), size));
        return p;
    }

    private static void bonus() throws Exception {
        Path small = subset("flow.bin", 6007);
        try (Session session = new Session("B1", 1000, 120)) {
            TransferResult r = send(session, small, "gbn 0 0 10 0");
            match(session, small, r);
            require(r.zeroWindowPauses > 0 && r.windowProbes > 0 && r.packets == 7 && r.retransmissions == 0,
                    "B1 must pause, probe, reopen and not count probes as DATA");
            System.out.println("Zero-window pauses: " + r.zeroWindowPauses + "; probes: " + r.windowProbes);
            pass("B", "B1 limited receive buffer, byte window and Zero Window Probe");
        }

        // Drop one specific packet once. Count each real DATA attempt to prove SR
        // does not retransmit other correctly received out-of-order packets.
        Path srFile = subset("sr-gap.bin", 48007);
        try (Session session = new Session("B2")) {
            Map<Long, Integer> attempts = new HashMap<>();
            TransferRunner runner = new TransferRunner("127.0.0.1", session.receiver.getBoundPort(), 5, null, SEED) {
                @Override protected ChannelSimulator newChannel(SendCommand cmd) {
                    return new ChannelSimulator(1, 5, 0, SEED) {
                        private Long first;
                        @Override public synchronized void sendAsync(DatagramSocket socket, byte[] wire, SocketAddress target) {
                            MiniTcpPacket p = MiniTcpPacket.fromBytes(wire);
                            if (p.getFlags() == Flags.DATA) {
                                if (first == null) first = p.getSeqNum();
                                long offset = TransferProtocol.distance(first, p.getSeqNum());
                                int n = attempts.merge(offset, 1, Integer::sum);
                                if (offset == 18 && n == 1) {
                                    System.out.println("[LOSS] deterministic index 18");
                                    return;
                                }
                            }
                            super.sendAsync(socket, wire, target);
                        }
                    };
                }
            };
            System.out.println("Enter command: " + command(srFile, "sr 0 0 5 0"));
            TransferResult r = runner.run(parse(srFile, "sr 0 0 5 0"));
            r.print(System.out);
            match(session, srFile, r);
            require(r.packets == 50 && r.retransmissions == 1 && attempts.get(18L) == 2,
                    "SR must retry only the dropped segment: " + attempts);
            for (Map.Entry<Long,Integer> e : attempts.entrySet())
                require(e.getKey() == 18 || e.getValue() == 1, "Unnecessary SR retransmission");
            // Compare real GBN and SR with exactly the same per-segment/attempt faults.
            String comparison = console(session.runner(), "compare_sr \"" + srFile + "\" 0.05 5\nexit\n",
                    output.resolve("cwnd_plot.png"));
            require(comparison.contains("GBN ->") && comparison.contains("SR ->")
                    && !comparison.contains("Status: CONNECTION_ERROR") && comparison.contains("Status: OK"),
                    "B2 Goodput comparison failed");
            pass("B", "B2 individual ACKs, out-of-order buffer, one timer per segment, matched GBN/SR comparison");
        }

        Path compareFile = subset("compare.bin", 96000);
        try (Session session = new Session("B3")) {
            String result = console(session.runner(), "compare_cc \"" + compareFile + "\" 0.03 10\nexit\n",
                    output.resolve("cwnd_plot.png"));
            require(result.contains("Reno ->") && result.contains("Tahoe ->")
                    && result.contains("Comparison chart saved to tahoe_vs_reno.png")
                    && !result.contains("Status: CONNECTION_ERROR"), "B3 comparison failed");
            require(ImageIO.read(output.resolve("tahoe_vs_reno.png").toFile()) != null,
                    "B3 invalid comparison image");
            pass("B", "B3 Tahoe vs Reno on matched loss decisions; genuine comparison PNG");
        }

        try (Session session = new Session("B4"); LiveDashboard dashboard = new LiveDashboard()) {
            dashboard.enable();
            TransferRunner runner = session.runner();
            runner.setMonitor(dashboard);
            ExecutorService worker = Executors.newSingleThreadExecutor();
            try {
                Future<TransferResult> future = worker.submit(() -> runner.run(parse(compareFile, "gbn 0 0 20 0")));
                long until = System.nanoTime() + 5_000_000_000L;
                boolean sawLiveSamples = false;
                while (System.nanoTime() < until && !future.isDone()) {
                    if (dashboard.isActive() && dashboard.sampleCount() >= 3) {
                        sawLiveSamples = true;
                        break;
                    }
                    Thread.sleep(20);
                }
                TransferResult r = future.get(30, TimeUnit.SECONDS);
                r.print(System.out);
                match(session, compareFile, r);
                require(sawLiveSamples, "Dashboard did not update during the transfer");
                dashboard.saveSnapshot(output.resolve("dashboard.png"));
                require(ImageIO.read(output.resolve("dashboard.png").toFile()) != null, "Dashboard image failed");
                System.out.println("Dashboard live samples: " + dashboard.sampleCount()
                        + "; headless=" + java.awt.GraphicsEnvironment.isHeadless());
            } finally { worker.shutdownNow(); }
            String text = console(session.runner(), "dashboard on\ndashboard off\nexit\n",
                    output.resolve("cwnd_plot.png"));
            require(text.contains("Real-time dashboard enabled.") && text.contains("Real-time dashboard disabled."),
                    "Dashboard CLI commands");
            pass("B", "B4 live sampling while transfer is active, Swing rendering and CLI on/off");
        }
    }

    private static void extras() throws Exception {
        RenoState reno = new RenoState(1,16);
        reno.onTimeout(0);
        require(reno.getCwndSegments() == 1 && reno.getSsthreshSegments() == 1, "Reno minimum threshold");
        RenoState recovery = new RenoState(10,16);
        for (int i=0;i<3;i++) recovery.onDuplicateAck(10,20);
        require(recovery.getCwndSegments() == 8 && recovery.getSsthreshSegments() == 5, "Reno triple duplicates");
        recovery.onNewAck(11,1,true);
        require(recovery.getPhase() == RenoState.Phase.CONGESTION_AVOIDANCE && recovery.getCwndSegments() == 5, "Reno exits on next ACK");
        TahoeController tahoe = new TahoeController();
        for (int i=0;i<9;i++) tahoe.onNewAck();
        tahoe.onTripleDuplicateAck();
        require(tahoe.cwndBytes() == 1000 && tahoe.ssthreshBytes() == 5000, "Tahoe reset differs from Reno");
        pass("E", "Reno/Tahoe exact educational formulas");

        // Same initial index/retry has the same loss/corruption decision, even
        // when starting sequence numbers and interleaving are different.
        LossCorruptionSimulator a = new LossCorruptionSimulator(0.3,0.2,2026L,true);
        LossCorruptionSimulator b = new LossCorruptionSimulator(0.3,0.2,2026L,true);
        Map<Long,Integer> decisions = new HashMap<>();
        long[] orderA = {0,1,2,1,3,2,4,0};
        long[] orderB = {0,2,1,4,3,0,2,1};
        Map<Long,Integer> counts = new HashMap<>();
        for (long index : orderA) {
            int attempt = counts.merge(index,1,Integer::sum);
            var result = a.apply(new MiniTcpPacket(100+index,0,Flags.DATA,65535,new byte[1000]).toBytes());
            decisions.put(index*100+attempt, result.isDropped()?1:result.isCorrupted()?2:0);
        }
        counts.clear();
        for (long index : orderB) {
            int attempt = counts.merge(index,1,Integer::sum);
            var result = b.apply(new MiniTcpPacket(900+index,0,Flags.DATA,65535,new byte[1000]).toBytes());
            require(decisions.get(index*100+attempt) == (result.isDropped()?1:result.isCorrupted()?2:0),
                    "Matched faults diverged");
        }
        pass("E", "Comparison loss/corruption decisions independent of send order");

        Path p = subset("retry.bin", 1007);
        try (Session session = new Session("retry")) {
            TransferRunner quick = new TransferRunner("127.0.0.1", session.receiver.getBoundPort(), 3, 100, SEED) {
                @Override protected GbnRto newRto(int delay) {
                    return new GbnRto() {
                        public int timeoutMs(){return 20;}
                        public void onSample(double ms){}
                        public void onTimeout(){}
                    };
                }
            };
            TransferResult failed = quick.run(parse(p, "gbn 1 0 0 0"));
            failed.print(System.out);
            require(failed.status == TransferResult.Status.CONNECTION_ERROR
                    && session.receiver.getConnectionState() == ReceiverHandshake.State.LISTEN,
                    "Abort did not release receiver");
            TransferResult next = quick.run(parse(p, "gbn 0 0 0 0"));
            match(session, p, next);
            pass("E", "Immediate successful new transfer after total DATA loss/abort");
        }

        try (FileReceiver file = new FileReceiver(temp.resolve("buffer-check"),
                new TransferProtocol.Metadata("sr","test.bin",2000,0),1000,100)) {
            require(!file.accept(1,new byte[1000]), "SR must reserve capacity for missing base");
            require(file.accept(0,new byte[1000]) && file.availableBytes()==0
                    && !file.accept(1,new byte[1000]) && file.bufferedBytes()==1000, "Receiver buffer must be bounded");
            Thread.sleep(130);
            file.drainReady();
            require(file.availableBytes()==1000 && file.accept(1,new byte[1000]), "Buffer did not reopen");
        }
        pass("E", "Actual byte-buffer capacity and missing-base reservation");

        try (Session session = new Session("sr-edges", 3000, 15)) {
            Path empty = subset("empty-sr.bin",0);
            match(session, empty, send(session, empty, "sr 0 0 0 0"));
            Path mixed = subset("sr-mixed.bin",16007);
            match(session, mixed, send(session, mixed, "sr 0.05 0.15 2 0.2"));
            pass("E", "SR empty, partial tail, corruption, reordering and small receive buffer");
        }
    }
}
