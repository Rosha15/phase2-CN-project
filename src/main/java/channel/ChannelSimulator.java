package channel;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.SocketAddress;
import java.util.Random;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

public class ChannelSimulator {
    private final double delayProb;
    private final int delayMs;
    private final double reorderProb;
    private final Random random;
    private final ScheduledExecutorService scheduler;
    private final ConcurrentLinkedQueue<PendingDatagram> reorderHoldQueue;
    private final LossCorruptionSimulator dataFaults;

    private static final class PendingDatagram {
        final byte[] data;
        final SocketAddress target;
        final DatagramSocket socket;

        PendingDatagram(byte[] data, SocketAddress target, DatagramSocket socket) {
            this.data = data;
            this.target = target;
            this.socket = socket;
        }
    }

    public ChannelSimulator(double delayProb, int delayMs, double reorderProb, Long seed) {
        this(delayProb, delayMs, reorderProb, 0.0, 0.0, seed);
    }

    /** Backward-compatible extension: loss/corruption affect DATA packets only. */
    public ChannelSimulator(double delayProb, int delayMs, double reorderProb,
                            double lossProb, double corruptProb, Long seed) {
        this.dataFaults = new LossCorruptionSimulator(lossProb, corruptProb, seed);
        this.delayProb = Math.max(0.0, Math.min(1.0, delayProb));
        this.delayMs = Math.max(0, delayMs);
        this.reorderProb = Math.max(0.0, Math.min(1.0, reorderProb));
        this.random = seed != null ? new Random(seed) : new Random();
        this.scheduler = Executors.newScheduledThreadPool(4);
        this.reorderHoldQueue = new ConcurrentLinkedQueue<>();
    }

    public void sendAsync(DatagramSocket socket, byte[] payloadBytes, SocketAddress destination) {
        LossCorruptionSimulator.Result fault = dataFaults.apply(payloadBytes);
        if (fault.isDropped()) {
            System.out.println("[LOSS] DATA datagram dropped by channel");
            return;
        }
        if (fault.isCorrupted()) {
            System.out.println("[CORRUPT] DATA bit flipped after checksum");
        }
        byte[] copy = fault.getBytes();
        long extraDelay = 0;

        if (delayMs > 0 && random.nextDouble() < delayProb) {
            extraDelay += delayMs;
        }

        if (reorderProb > 0 && random.nextDouble() < reorderProb) {
            PendingDatagram held = new PendingDatagram(copy, destination, socket);
            reorderHoldQueue.add(held);
            long holdDelay = Math.max(15L, delayMs > 0 ? delayMs : 25L);
            scheduler.schedule(() -> {
                if (reorderHoldQueue.remove(held)) {
                    transmitNow(held.socket, held.data, held.target);
                }
            }, holdDelay, TimeUnit.MILLISECONDS);
            return;
        }

        PendingDatagram earlierHeld = reorderHoldQueue.poll();
        if (earlierHeld != null) {
            transmitNow(earlierHeld.socket, earlierHeld.data, earlierHeld.target);
        }

        if (extraDelay > 0) {
            scheduler.schedule(() -> transmitNow(socket, copy, destination), extraDelay, TimeUnit.MILLISECONDS);
        } else {
            transmitNow(socket, copy, destination);
        }
    }

    private void transmitNow(DatagramSocket socket, byte[] data, SocketAddress destination) {
        try {
            if (socket != null && !socket.isClosed() && destination != null) {
                DatagramPacket dp = new DatagramPacket(data, data.length, destination);
                socket.send(dp);
            }
        } catch (Exception ignored) {
        }
    }

    public void flushAndShutdown() {
        PendingDatagram item;
        while ((item = reorderHoldQueue.poll()) != null) {
            transmitNow(item.socket, item.data, item.target);
        }
        scheduler.shutdown();
        try {
            scheduler.awaitTermination(500, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }
}