package visualization;

import sender.TransferStatistics;

/** Optional observer for the live dashboard. The protocol works without a GUI. */
public interface TransferMonitor {
    TransferMonitor NONE = new TransferMonitor() {};
    default void start(String label, TransferStatistics stats) {}
    default void window(double cwndBytes, double ssthreshBytes) {}
    default void end() {}
}
