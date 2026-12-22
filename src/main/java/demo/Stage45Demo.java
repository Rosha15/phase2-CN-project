package demo;

import channel.ChannelSimulator;
import receiver.MiniTcpReceiver;
import sender.*;
import transfer.TransferProtocol;
import visualization.*;
import java.nio.file.*;
import java.util.Scanner;

public final class Stage45Demo {
    private Stage45Demo() {}
    public static void main(String[] args) throws Exception {
        if(args.length>0 && args[0].equals("receiver")) {
            int port=args.length>1?Integer.parseInt(args[1]):9000;
            Path dir=args.length>2?Paths.get(args[2]):Paths.get(".");
            new MiniTcpReceiver(port,new ChannelSimulator(0,0,0,null),dir).serveForever();
            return;
        }
        if(args.length==0 || !args[0].equals("sender")){
            System.out.println("Usage: receiver [port] [output-directory] | sender [host] [port]");return;
        }
        String host=args.length>1?args[1]:"127.0.0.1";
        int port=args.length>2?Integer.parseInt(args[2]):9000;
        CwndHistory latest=null;
        System.out.println("Mini-TCP Sender ready.");
        try(Scanner sc=new Scanner(System.in)){
            while(true){
                System.out.print("Enter command: ");System.out.flush();
                if(!sc.hasNextLine())break;
                String command=sc.nextLine().trim();
                if(command.equals("exit")){System.out.println("Bye.");break;}
                if(command.equals("plot")){
                    if(latest==null){System.out.println("Status: INVALID_INPUT (No completed GBN transfer)");continue;}
                    try { CwndPlotter.save(latest,Paths.get("cwnd_plot.png"));System.out.println("Congestion control chart saved to cwnd_plot.png"); }
                    catch(Exception ex){System.out.println("Status: CONNECTION_ERROR ("+ex.getMessage()+")");}
                    continue;
                }
                String[] parts=command.split("\\s+");
                if(parts.length!=7 || !parts[0].equals("send")){System.out.println("Status: INVALID_INPUT");continue;}
                MiniTcpSender sender=null;
                try{
                    Path file=Paths.get(parts[1]);String mode=parts[2];
                    if(!mode.equals(TransferProtocol.RAW)&&!mode.equals(TransferProtocol.GBN))
                        throw new IllegalArgumentException("Stage 4/5 demo supports raw and gbn; merge person 1's Stop-and-Wait sender separately");
                    if(!Files.isRegularFile(file)||!Files.isReadable(file))throw new IllegalArgumentException("Unreadable file");
                    int delay=Integer.parseInt(parts[5]);
                    new TransferProtocol.Metadata(mode,file.getFileName().toString(),Files.size(file),delay);
                    double loss=Double.parseDouble(parts[3]), corrupt=Double.parseDouble(parts[4]), reorder=Double.parseDouble(parts[6]);
                    ChannelSimulator channel=new ChannelSimulator(1,delay,reorder,loss,corrupt,null);
                    sender=new MiniTcpSender(host,port,channel,5,Math.max(500,2*delay+500));
                    latest=null;
                    TransferProtocol.Report report;
                    if(mode.equals(TransferProtocol.GBN)){
                        GbnTransferResult result=new GbnSender(sender,new ReferenceReno(),new ReferenceRto(delay)).send(file,delay);
                        report=result.report;latest=result.history;
                        System.out.println("Packets Sent: "+result.packetsSent+" (Retransmissions: "+result.retransmissions+")");
                        System.out.println("Timeouts: "+result.timeouts+" | FastRtx: "+result.fastRetransmits);
                        System.out.println("Max In Flight: "+result.maxInFlight);
                    }else{
                        report=sender.sendRaw(file,delay);
                        System.out.println("Packets Sent: "+TransferProtocol.chunks(Files.size(file))+" (Retransmissions: 0)");
                    }
                    System.out.println("Mode: "+mode+"\nStatus: OK\nFile: "+file.getFileName()+" ("+Files.size(file)+" bytes)");
                    System.out.println("Received Bytes: "+report.bytes+"\nIntegrity: "+(report.matches(file)?"MATCH":"MISMATCH"));
                }catch(IllegalArgumentException ex){System.out.println("Status: INVALID_INPUT ("+ex.getMessage()+")");}
                catch(Exception ex){System.out.println("Status: CONNECTION_ERROR ("+ex.getMessage()+")");}
                finally{if(sender!=null)sender.abort();}
            }
        }
    }
}
