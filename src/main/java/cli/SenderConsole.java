package cli;

import transfer.TransferProtocol;
import visualization.CwndHistory;
import visualization.CwndPlotter;
import visualization.ComparisonPlotter;
import visualization.LiveDashboard;

import java.awt.GraphicsEnvironment;
import java.io.PrintStream;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Locale;
import java.util.Scanner;

public final class SenderConsole {
    private final TransferRunner runner;
    private final Path plotFile;
    private CwndHistory latest;

    public SenderConsole(TransferRunner runner) { this(runner, Paths.get("cwnd_plot.png")); }
    public SenderConsole(TransferRunner runner, Path plotFile) {
        this.runner = runner;
        this.plotFile = plotFile;
    }

    private Path sibling(String name) { return plotFile.resolveSibling(name); }

    public void run(Scanner input, PrintStream out) {
        out.println("Mini-TCP Sender ready.");
        try (LiveDashboard dashboard = new LiveDashboard()) {
            runner.setMonitor(dashboard);
            while (true) {
                out.print("Enter command: ");
                out.flush();
                if (!input.hasNextLine()) return;
                CommandParser.Command command;
                try { command = CommandParser.parse(input.nextLine()); }
                catch (CommandParser.InvalidInput ex) {
                    TransferResult.invalid(ex.filename, ex.getMessage()).print(out);
                    continue;
                }

                switch (command.kind) {
                    case EXIT:
                        out.println("Bye.");
                        return;
                    case PLOT:
                        plot(out);
                        break;
                    case DASHBOARD_ON:
                        dashboard.enable();
                        out.println("Real-time dashboard enabled.");
                        if (GraphicsEnvironment.isHeadless())
                            out.println("[DASHBOARD] Headless mode: live samples and PNG snapshot; no window.");
                        break;
                    case DASHBOARD_OFF:
                        dashboard.disable();
                        out.println("Real-time dashboard disabled.");
                        break;
                    case COMPARE_CC:
                        compare(command.send, true, out);
                        saveDashboard(dashboard, out);
                        break;
                    case COMPARE_SR:
                        compare(command.send, false, out);
                        saveDashboard(dashboard, out);
                        break;
                    case SEND:
                        latest = null;
                        TransferResult result = runner.run(command.send);
                        if (result.status == TransferResult.Status.OK) latest = result.history;
                        result.print(out);
                        saveDashboard(dashboard, out);
                        break;
                }
            }
        } finally {
            runner.setMonitor(null);
        }
    }

    private void saveDashboard(LiveDashboard dashboard, PrintStream out) {
        if (!dashboard.isEnabled() || dashboard.sampleCount() == 0) return;
        try {
            dashboard.saveSnapshot(sibling("dashboard.png"));
            out.println("Dashboard snapshot saved to dashboard.png");
        } catch (Exception ex) { out.println("[ERROR] Dashboard snapshot: " + ex.getMessage()); }
    }

    private void plot(PrintStream out) {
        if (latest == null) {
            out.println("Status: INVALID_INPUT");
            out.println("[ERROR] No congestion history for latest transfer");
            return;
        }
        try {
            CwndPlotter.save(latest, plotFile);
            out.println("Congestion control chart saved to " + plotFile.getFileName());
        } catch (Exception ex) {
            out.println("Status: CONNECTION_ERROR");
            out.println("[ERROR] Unable to save plot: " + ex.getMessage());
        }
    }

    private void compare(SendCommand command, boolean compareCc, PrintStream out) {
        out.println("[COMPARE] Same file, channel parameters and matched fault seed " + TransferRunner.COMPARISON_SEED);
        TransferResult first = runner.runComparison(command, false);
        TransferResult second = runner.runComparison(compareCc ? command : command.withMode(TransferProtocol.SR), compareCc);
        String firstName = compareCc ? "Reno" : "GBN";
        String secondName = compareCc ? "Tahoe" : "SR";
        printComparison(firstName, first, out);
        printComparison(secondName, second, out);
        latest = first.history;
        if (first.status != TransferResult.Status.OK || second.status != TransferResult.Status.OK
                || !"MATCH".equals(first.integrity) || !"MATCH".equals(second.integrity)) {
            out.println("Status: CONNECTION_ERROR");
            out.println("[ERROR] Comparison needs two successful transfers");
            return;
        }
        if (compareCc) {
            try {
                ComparisonPlotter.save(first.history, second.history, sibling("tahoe_vs_reno.png"));
                out.println("Comparison chart saved to tahoe_vs_reno.png");
            } catch (Exception ex) { out.println("[ERROR] Comparison chart: " + ex.getMessage()); }
        }
        out.println("Status: OK");
    }

    private void printComparison(String name, TransferResult r, PrintStream out) {
        out.printf(Locale.ROOT, "%s -> Completion Time: %.2f s | Goodput: %.2f KiB/s | Retransmissions: %d | Integrity: %s%n",
                name, r.completionSeconds, r.goodputKiB, r.retransmissions, r.integrity);
        r.print(out);
    }
}
