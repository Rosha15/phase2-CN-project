package cli;

import channel.ChannelSimulator;
import receiver.MiniTcpReceiver;
import java.nio.file.*;

public final class ReceiverMain {
    public static void main(String[] args) {
        try {
            if(args.length>2)throw new IllegalArgumentException("Usage: ReceiverMain [port] [output-directory]");
            int port=args.length==0?9000:Integer.parseInt(args[0]);
            if(port<1||port>65535)throw new IllegalArgumentException("Invalid port");
            Path output=args.length<2?Paths.get("."):Paths.get(args[1]);
            Files.createDirectories(output);
            new MiniTcpReceiver(port,new ChannelSimulator(0,0,0,null),output).serveForever();
        }catch(Exception ex){System.out.println("Status: CONNECTION_ERROR");System.out.println("[ERROR] "+ex.getMessage());}
    }
}
