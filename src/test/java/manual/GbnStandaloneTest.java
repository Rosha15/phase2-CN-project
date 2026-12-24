
package manual;

import channel.ChannelSimulator;
import packet.ChecksumUtil;
import packet.MiniTcpPacket;
import receiver.GbnReceiverEngine;
import sender.RenoSender;
import sender.RenoState;
import sender.RttEstimator;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.atomic.AtomicReference;

public class GbnStandaloneTest {

    public static void main(String[] args) throws Exception {

        int mss = 1000;
        int windowSize = 4;
        long initialSeq = 1000;

        byte[] source = new byte[20000];
        new Random(7).nextBytes(source);

        ChannelSimulator channel = new ChannelSimulator(
                0.2, 30, 0.2, 0.08, 0.02, 42L
        );

        DatagramSocket receiverSocket = new DatagramSocket(
                new InetSocketAddress(
                        InetAddress.getByName("127.0.0.1"), 0
                )
        );

        receiverSocket.setSoTimeout(1000);

        InetSocketAddress receiverAddress = new InetSocketAddress(
                InetAddress.getByName("127.0.0.1"),
                receiverSocket.getLocalPort()
        );

        GbnReceiverEngine receiver = new GbnReceiverEngine(
                initialSeq, mss, 65535, channel
        );

        AtomicReference<Throwable> receiverError =
                new AtomicReference<>();

        Thread receiverThread = new Thread(() -> {
            try {
                while (!Thread.currentThread().isInterrupted()) {

                    DatagramPacket datagram = new DatagramPacket(
                            new byte[65535], 65535
                    );

                    try {
                        receiverSocket.receive(datagram);
                    } catch (java.net.SocketTimeoutException ignored) {
                        continue;
                    }

                    byte[] raw = Arrays.copyOfRange(
                            datagram.getData(),
                            datagram.getOffset(),
                            datagram.getOffset() + datagram.getLength()
                    );

                    if (!ChecksumUtil.isValid(raw)) {
                        continue;
                    }

                    MiniTcpPacket packet =
                            MiniTcpPacket.fromBytes(raw);

                    receiver.handleDataSegment(
                            packet,
                            receiverSocket,
                            datagram.getSocketAddress()
                    );
                }
            } catch (Throwable error) {
                receiverError.set(error);
            }
        });

        receiverThread.start();

        DatagramSocket senderSocket = new DatagramSocket();

        RenoSender sender = new RenoSender(
                senderSocket,
                receiverAddress,
                channel,
                mss,
                windowSize,
                20,
                new RttEstimator() { @Override public long getRtoMs() { return 300; } },
                new RenoState(1.0, 16.0)
        );

        try {
            RenoSender.Result result = sender.sendFile(
                    source, initialSeq, 0
            );

            receiverThread.interrupt();
            receiverThread.join(2000);

            if (receiverError.get() != null) {
                throw new RuntimeException(receiverError.get());
            }

            byte[] received =
                    receiver.getState().getReassembledBytes();

            boolean match = Arrays.equals(source, received);

            System.out.println("\n========== Standalone Reno/GBN receiver TEST RESULT ==========");
            System.out.println("Success: " + result.success);
            System.out.println("Source bytes: " + source.length);
            System.out.println("Received bytes: " + received.length);
            System.out.println("File match: " + match);
            System.out.println("Packets sent: " + result.packetsSent);
            System.out.println("Retransmissions: " + result.retransmissions);
            System.out.println("Timeouts: " + result.timeouts);
            System.out.println("Fast retransmits: " + result.fastRetransmits);
            System.out.println("Elapsed seconds: " + result.elapsedSeconds);
            System.out.println("=====================================");

            if (!result.success || !match || receiverThread.isAlive()) {
                throw new AssertionError("Standalone Reno/GBN receiver test failed");
            }

        } finally {
            senderSocket.close();
            receiverSocket.close();
            channel.awaitIdle(3000);
            channel.flushAndShutdown();
        }
    }
}
