
package receiver;

import channel.ChannelSimulator;
import packet.Flags;
import packet.MiniTcpPacket;

import java.net.DatagramSocket;
import java.net.SocketAddress;

public class GbnReceiverEngine {

    private final GbnReceiverState state;
    private final ChannelSimulator channel;
    private final long advertisedWindow;

    public GbnReceiverEngine(
            long initialSeqNum,
            int mss,
            long advertisedWindow,
            ChannelSimulator channel
    ) {
        if (channel == null) {
            throw new IllegalArgumentException("Channel is required");
        }

        this.state = new GbnReceiverState(initialSeqNum, mss);
        this.advertisedWindow = advertisedWindow & 0xFFFFFFFFL;
        this.channel = channel;
    }

    public void handleDataSegment(
            MiniTcpPacket packet,
            DatagramSocket socket,
            SocketAddress senderAddr
    ) {
        if (packet == null || socket == null || senderAddr == null
                || !packet.hasFlag(Flags.DATA)) {
            return;
        }

        GbnReceiveOutcome outcome = state.onDataPacket(packet);

        if (outcome.acceptedInOrder) {
            System.out.println(
                    "[GBN_RECV] Accepted Seq #" + outcome.packetSeqNum
                            + " (" + outcome.bytesWritten
                            + " bytes) -> ACK #" + outcome.cumulativeAckNum
            );
        } else if (outcome.outOfOrderDiscarded) {
            System.out.println(
                    "[OUT_OF_ORDER] Expected Seq #"
                            + state.getExpectedSeqNum()
                            + ", got #" + outcome.packetSeqNum
                            + " -> discarded, resent cumulative ACK #"
                            + outcome.cumulativeAckNum
            );
        } else if (outcome.duplicateDiscarded) {
            System.out.println(
                    "[DUP_DATA] Duplicate Seq #"
                            + outcome.packetSeqNum
                            + " -> discarded, resent cumulative ACK #"
                            + outcome.cumulativeAckNum
            );
        }

        MiniTcpPacket ack = new MiniTcpPacket(
                0L,
                outcome.cumulativeAckNum,
                Flags.ACK,
                advertisedWindow,
                new byte[0]
        );

        channel.sendAsync(socket, ack.toBytes(), senderAddr);
    }

    public GbnReceiverState getState() {
        return state;
    }
}
