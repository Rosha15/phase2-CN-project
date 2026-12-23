package demo;

import channel.ChannelSimulator;
import receiver.MiniTcpReceiver;
import sender.MiniTcpSender;

public final class Stage12Demo {
    private Stage12Demo() {}

    public static void main(String[] args) throws Exception {
        if (args.length == 0) {
            System.out.println("Usage: receiver [port] | sender [host] [port]");
            return;
        }
        if (args[0].equals("receiver")) {
            int port = args.length > 1 ? Integer.parseInt(args[1]) : 9000;
            MiniTcpReceiver receiver = new MiniTcpReceiver(port,
                    new ChannelSimulator(0, 0, 0, null));
            receiver.serveForever();
        } else if (args[0].equals("sender")) {
            String host = args.length > 1 ? args[1] : "127.0.0.1";
            int port = args.length > 2 ? Integer.parseInt(args[2]) : 9000;
            MiniTcpSender sender = new MiniTcpSender(host, port,
                    new ChannelSimulator(0, 0, 0, null), 5, 400);
            if (!sender.connectThreeWayHandshake()) {
                System.out.println("Status: CONNECTION_ERROR (handshake)");
                return;
            }
            System.out.println("[CONN] SYN -> SYN-ACK -> ACK (ESTABLISHED)");
            sender.closeGracefully(200);
            System.out.println("[CONN] FIN -> FIN-ACK -> ACK (TIME_WAIT -> CLOSED)");
        } else {
            System.out.println("Unknown mode: " + args[0]);
        }
    }
}
