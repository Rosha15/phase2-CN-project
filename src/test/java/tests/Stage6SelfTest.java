package tests;

import cli.*;
import channel.ChannelSimulator;
import packet.Flags;
import packet.MiniTcpPacket;
import receiver.MiniTcpReceiver;
import sender.*;
import transfer.TransferProtocol;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import javax.imageio.ImageIO;

public final class Stage6SelfTest {
    private static Path root, source, partial;
    private static int passed;
    interface Test {void run() throws Exception;}
    static void require(boolean value,String reason){if(!value)throw new AssertionError(reason);}
    static void check(String name,Test test)throws Exception{
        test.run();passed++;System.out.println("[PASS] "+name);
    }
    static String send(Path file,String params){return "send \""+file+"\" "+params;}
    static SendCommand parse(Path file,String params)throws Exception{return CommandParser.parse(send(file,params)).send;}
    static void invalid(String command)throws Exception{
        boolean failed=false;try{CommandParser.parse(command);}catch(CommandParser.InvalidInput ex){failed=true;}
        require(failed,"Should reject "+command);
    }
    static class Session implements AutoCloseable{
        final MiniTcpReceiver r;
        final Thread t;
        final AtomicReference<Throwable> error=new AtomicReference<>();
        Session()throws Exception{
            r=new MiniTcpReceiver(0,new ChannelSimulator(0,0,0,null),root.resolve("received"));
            t=new Thread(()->{try{r.serveForever();}catch(Throwable ex){error.set(ex);}});t.start();
            long until=System.nanoTime()+2_000_000_000L;
            while(r.getBoundPort()<0&&System.nanoTime()<until)Thread.sleep(5);
            require(r.getBoundPort()>0,"Receiver failed to bind");
        }
        TransferRunner runner(){return new TransferRunner("127.0.0.1",r.getBoundPort(),5,null,71L);}
        public void close()throws Exception{r.stop();t.join(3000);require(!t.isAlive(),"Receiver alive");if(error.get()!=null)throw new AssertionError(error.get());}
    }
    static String console(TransferRunner runner,Path plot,String commands)throws Exception{
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        try(Scanner input=new Scanner(commands);PrintStream out=new PrintStream(bytes,true,"UTF-8")){
            new SenderConsole(runner,plot).run(input,out);
        }
        return bytes.toString("UTF-8");
    }
    static void match(TransferResult r,Path original)throws Exception{
        require(r.status==TransferResult.Status.OK&&r.integrity.equals("MATCH"),"Transfer failed: "+r.detail);
        require(Arrays.equals(Files.readAllBytes(original),Files.readAllBytes(root.resolve("received").resolve("recv_"+original.getFileName()))),"Actual bytes differ");
    }
    static void rates(TransferResult r){
        require(r.completionSeconds>0,"Completion time");
        require(Math.abs(r.throughputKiB-r.bytesAttempted/1024.0/r.completionSeconds)<1e-8,"Throughput");
        require(Math.abs(r.goodputKiB-r.receivedBytes/1024.0/r.completionSeconds)<1e-8,"Goodput");
    }
    static int freePort()throws IOException{try(DatagramSocket socket=new DatagramSocket(0)){return socket.getLocalPort();}}
    public static void main(String[] args)throws Exception{
        root=Files.createTempDirectory("stage6-");source=root.resolve("sample file.bin");partial=root.resolve("partial.bin");
        byte[] data=new byte[512000];new Random(911).nextBytes(data);Files.write(source,data);Files.write(partial,Arrays.copyOf(data,1007));
        try{
            check("Parser: all four modes and quoted file paths",()->{
                for(String m:Arrays.asList("raw","stop_and_wait","gbn","sr")){
                    SendCommand cmd=parse(source,m+" 0.1 0 12 1");
                    require(cmd.file.equals(source)&&cmd.size==512000&&cmd.mode.equals(m)&&cmd.delayMs==12&&cmd.loss==.1&&cmd.reorder==1,"Parsed fields");
                }
                require(CommandParser.parse(" plot ").kind==CommandParser.Kind.PLOT,"plot");
                require(CommandParser.parse("exit").kind==CommandParser.Kind.EXIT,"exit");
            });
            check("Reject missing file, directory, incomplete, extra and invalid mode",()->{
                invalid(send(root.resolve("missing.bin"),"gbn 0 0 0 0"));
                invalid(send(root,"raw 0 0 0 0"));
                invalid(send(source,"raw 0 0 0"));
                invalid(send(source,"gbn 0 0 0 0 0"));
                invalid(send(source,"srr 0 0 0 0"));
                invalid("send \"broken");invalid("exit extra");invalid("plot extra");
            });
            check("Reject malformed, out-of-range and nonfinite numeric arguments",()->{
                for(String params:Arrays.asList("raw NaN 0 0 0","gbn 0 Infinity 0 0","raw -0.1 0 0 0",
                        "gbn 0 0 -1 0","gbn 0 0 1.5 0","gbn 0 0 60001 0","gbn 0 0 0 1.1","gbn 0 0 999999999999 0"))
                    invalid(send(source,params));
            });
            check("Invalid input never starts transfer; full result block and exit",()->{
                TransferRunner noNetwork=new TransferRunner("127.0.0.1",9000){
                    public TransferResult run(SendCommand cmd){throw new AssertionError("Invalid input started network");}
                };
                String log=console(noNetwork,root.resolve("none.png"),"send missing.bin gbn 0 0 0 0\nplot\nexit\n");
                require(log.contains("Status: INVALID_INPUT")&&log.contains("File: missing.bin")&&log.contains("Packets Sent: -")
                        &&log.contains("Completion Time: -")&&log.contains("Integrity: -")&&log.contains("Bye."),"Invalid block/exit");
                require(!Files.exists(root.resolve("none.png")),"Plot invented");
            });
            check("Raw complete loss: attempted bytes, zero goodput, MISMATCH, no RTO",()->{
                try(Session s=new Session()){
                    TransferResult r=s.runner().run(parse(source,"raw 1 0 0 0"));
                    require(r.status==TransferResult.Status.OK&&r.integrity.equals("MISMATCH"),"Raw status/integrity");
                    require(r.packets==512&&r.retransmissions==0&&r.bytesAttempted==512000&&r.receivedBytes==0,"Raw counts");
                    require(r.goodputKiB==0&&Double.isNaN(r.estRttMs)&&Double.isNaN(r.rtoMs),"Raw fields");
                    rates(r);
                }
            });
            check("GBN clean sample: exact full report, no retransmission, correct rates",()->{
                try(Session s=new Session()){
                    long start=System.nanoTime();
                    TransferResult r=s.runner().run(parse(source,"gbn 0 0 0 0"));
                    double wall=(System.nanoTime()-start)/1e9;
                    match(r,source);rates(r);
                    require(r.packets==512&&r.bytesAttempted==512000&&r.retransmissions==0,"Clean data counts");
                    require(r.fastRetransmits==0&&r.timeouts==0&&r.estRttMs>=0&&r.rtoMs>0,"RTT fields");
                    require(wall-r.completionSeconds>=0.08,"TIME_WAIT included in rates");
                    require(r.history!=null&&!r.history.snapshot().isEmpty(),"GBN history");
                }
            });
            check("GBN fast retransmit and timeout counters match actual DATA attempts",()->{
                Path p=root.resolve("gbn-fault.bin");Files.write(p,Arrays.copyOf(data,64007));
                final long[] actual=new long[2];
                try(Session s=new Session()){
                    TransferRunner runner=new TransferRunner("127.0.0.1",s.r.getBoundPort(),5,null,71L){
                        protected ChannelSimulator newChannel(SendCommand cmd){
                            return new ChannelSimulator(1,4,0,null){
                                long first=-1;boolean gapDropped,lastDropped;
                                @Override public synchronized void sendAsync(DatagramSocket socket,byte[] bytes,SocketAddress address){
                                    MiniTcpPacket packet=MiniTcpPacket.fromBytes(bytes);
                                    if(packet.getFlags()==Flags.DATA){
                                        actual[0]++;actual[1]+=packet.getPayloadLen();
                                        if(first<0)first=packet.getSeqNum();
                                        long i=TransferProtocol.distance(first,packet.getSeqNum());
                                        if(i==10&&!gapDropped){gapDropped=true;System.out.println("[TEST_DROP] GBN gap");return;}
                                        if(i==64&&!lastDropped){lastDropped=true;System.out.println("[TEST_DROP] Final 7-byte packet");return;}
                                    }
                                    super.sendAsync(socket,bytes,address);
                                }
                            };
                        }
                        protected GbnRto newRto(int delay){return new GbnRto(){
                            public int timeoutMs(){return 200;}
                            public void onSample(double ms){}
                            public void onTimeout(){}
                        };}
                    };
                    TransferResult r=runner.run(parse(p,"gbn 0 0 4 0"));
                    match(r,p);rates(r);
                    require(r.fastRetransmits>=1&&r.timeouts>=1,"Missing congestion events");
                    require(r.packets==actual[0]&&r.bytesAttempted==actual[1]&&r.retransmissions==r.packets-65,"Wrong GBN accounting");
                    require(r.throughputKiB>r.goodputKiB,"Retransmissions not counted");
                }
            });
            check("Stop-and-Wait partial final chunk retried: exact byte accounting",()->{
                try(Session s=new Session()){
                    TransferRunner runner=new TransferRunner("127.0.0.1",s.r.getBoundPort(),5,null,71L){
                        protected ChannelSimulator newChannel(SendCommand cmd){
                            return new ChannelSimulator(0,0,0,null){
                                boolean dropped;
                                @Override public synchronized void sendAsync(DatagramSocket socket,byte[] bytes,SocketAddress address){
                                    MiniTcpPacket p=MiniTcpPacket.fromBytes(bytes);
                                    if(!dropped&&p.getFlags()==Flags.DATA&&p.getPayloadLen()==7){dropped=true;System.out.println("[TEST_DROP] Seven-byte final segment");return;}
                                    super.sendAsync(socket,bytes,address);
                                }
                            };
                        }
                    };
                    TransferResult r=runner.run(parse(partial,"stop_and_wait 0 0 0 0"));
                    match(r,partial);rates(r);
                    require(r.packets==3&&r.retransmissions==1&&r.bytesAttempted==1014&&r.receivedBytes==1007&&r.timeouts==1,"Exact partial retry");
                    require(r.throughputKiB>r.goodputKiB&&r.fastRetransmits==0&&r.estRttMs>=0,"RTT/rates");
                }
            });
            check("Stop-and-Wait corruption: end-to-end file integrity",()->{
                Path p=root.resolve("corrupt.bin");Files.write(p,Arrays.copyOf(data,12007));
                try(Session s=new Session()){
                    TransferResult r=s.runner().run(parse(p,"stop_and_wait 0 .30 2 0"));
                    match(r,p);rates(r);require(r.retransmissions>0&&r.timeouts>0,"Fault not exercised");
                }
            });
            check("Empty GBN file: zero data, finite zero rates, no RTT sample",()->{
                Path p=root.resolve("empty.bin");Files.write(p,new byte[0]);
                try(Session s=new Session()){
                    TransferResult r=s.runner().run(parse(p,"gbn 0 0 0 0"));
                    match(r,p);rates(r);require(r.packets==0&&r.bytesAttempted==0&&r.goodputKiB==0&&r.throughputKiB==0,"Empty counters");
                    require(Double.isNaN(r.estRttMs),"No RTT sample");
                }
            });
            check("Connection error without receiver: exact bounded SYN timeouts, next command works",()->{
                TransferRunner offline=new TransferRunner("127.0.0.1",freePort(),3,60,55L);
                long start=System.nanoTime();
                TransferResult r=offline.run(parse(partial,"gbn 0 0 0 0"));
                require(r.status==TransferResult.Status.CONNECTION_ERROR&&r.packets==0&&r.timeouts==3,"Offline report");
                require(Double.isNaN(r.throughputKiB)&&r.integrity.equals("-"),"Unavailable fields");
                String log=console(offline,root.resolve("errorplot.png"),send(partial,"gbn 0 0 0 0")+"\nexit\n");
                require(log.contains("Status: CONNECTION_ERROR")&&log.contains("Timeouts: 3")&&log.contains("Bye."),"Console recovery");
                require(System.nanoTime()-start<5_000_000_000L,"Unbounded failed attempt");
            });
            check("Interactive loop: GBN, plot, invalid input, raw, exit",()->{
                try(Session s=new Session()){
                    Path plot=root.resolve("cwnd_plot.png");
                    String log=console(s.runner(),plot,send(partial,"gbn 0 0 0 0")+"\nplot\n"+
                            "send missing.bin gbn 0 0 0 0\n"+send(partial,"raw 0 0 0 0")+"\nplot\nexit\n");
                    require(log.contains("Mode: gbn")&&log.contains("Mode: raw")&&log.contains("Integrity: MATCH"),"Multi-send");
                    require(log.contains("Congestion control chart saved to cwnd_plot.png")&&ImageIO.read(plot.toFile())!=null,"PNG");
                    require(log.contains("No congestion history for latest transfer")&&log.contains("Status: INVALID_INPUT")&&log.contains("Bye."),"Recovery and latest plot");
                }
            });
            System.out.println("PASS "+passed+"/12 stage 6 tests");
        }finally{
            try(var paths=Files.walk(root)){for(Path p:paths.sorted(Comparator.reverseOrder()).toArray(Path[]::new))Files.deleteIfExists(p);}
        }
    }
}
