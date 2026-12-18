package demo;

import channel.ChannelSimulator;
import receiver.MiniTcpReceiver;
import sender.MiniTcpSender;
import transfer.TransferProtocol;
import java.nio.file.*;
import java.util.Scanner;

/** Stage-only console: full raw mode, with reliable sender algorithm reserved for person 1. */
public final class Stage23Demo {
    private Stage23Demo() {}
    public static void main(String[] args) throws Exception {
        if(args.length>0 && args[0].equals("receiver")) {
            int port=args.length>1?Integer.parseInt(args[1]):9000;
            Path directory=args.length>2 ? Paths.get(args[2]) : Paths.get(".");
            new MiniTcpReceiver(port,new ChannelSimulator(0,0,0,null),directory).serveForever();
            return;
        }
        if(args.length==0 || !args[0].equals("sender")) {System.out.println("Usage: receiver [port] [output-directory] | sender [host] [port]");return;}
        String host=args.length>1?args[1]:"127.0.0.1"; int port=args.length>2?Integer.parseInt(args[2]):9000;
        System.out.println("Mini-TCP Sender ready.");
        try(Scanner sc=new Scanner(System.in)) {
            while(true) {
                System.out.print("Enter command: "); System.out.flush();
                if(!sc.hasNextLine()) break;
                String line=sc.nextLine().trim(); if(line.equals("exit")){System.out.println("Bye.");break;}
                String[] parts=line.split("\\s+");
                if(parts.length!=7 || !parts[0].equals("send")) {System.out.println("Status: INVALID_INPUT");continue;}
                MiniTcpSender sender=null;
                try {
                    Path file=Paths.get(parts[1]);
                    if(!parts[2].equals("raw")) {System.out.println("Stage 3 person 2 demo: only raw is enabled. Stop-and-Wait sender belongs to person 1.");continue;}
                    double loss=Double.parseDouble(parts[3]), corrupt=Double.parseDouble(parts[4]), reorder=Double.parseDouble(parts[6]);
                    int delay=Integer.parseInt(parts[5]);
                    if(!Files.isRegularFile(file)||!Files.isReadable(file)) throw new IllegalArgumentException("Unreadable file");
                    new TransferProtocol.Metadata("raw",file.getFileName().toString(),Files.size(file),delay);
                    ChannelSimulator channel=new ChannelSimulator(1,delay,reorder,loss,corrupt,null);
                    sender=new MiniTcpSender(host,port,channel,5,Math.max(500,2*delay+500));
                    TransferProtocol.Report report=sender.sendRaw(file,delay);
                    System.out.println("Mode: raw\nStatus: OK\nFile: "+file.getFileName()+" ("+Files.size(file)+" bytes)");
                    System.out.println("Packets Sent: "+TransferProtocol.chunks(Files.size(file))+" (Retransmissions: 0)");
                    System.out.println("Received Bytes: "+report.bytes+"\nIntegrity: "+(report.matches(file)?"MATCH":"MISMATCH"));
                }catch(IllegalArgumentException ex){System.out.println("Status: INVALID_INPUT ("+ex.getMessage()+")");}
                catch(Exception ex){System.out.println("Status: CONNECTION_ERROR ("+ex.getMessage()+")");}
                finally{if(sender!=null)sender.abort();}
            }
        }
    }
}
