package tests;

import channel.ChannelSimulator;
import conn.ReceiverHandshake;
import packet.*;
import receiver.*;
import sender.MiniTcpSender;
import transfer.TransferProtocol;
import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;

/** Integration tests. Reliable send loop here is a test harness, NOT person 1's production RTO algorithm. */
public final class Stage23SelfTest {
    private interface Test {void run() throws Exception;}
    private static int count;
    private static Path root;
    private static void ok(boolean b,String s){if(!b)throw new AssertionError(s);}
    private static void check(String name,Test test)throws Exception{test.run();count++;System.out.println("[PASS] "+name);}
    public static void main(String[] args)throws Exception{
        root=Files.createTempDirectory("minitcp-stage23-");
        try{
            check("metadata round trip + invalid paths", Stage23SelfTest::metadata);
            check("reliable file writer: duplicate, order, partial final chunk", Stage23SelfTest::writer);
            check("raw writer: sort, omit gaps, deduplicate", Stage23SelfTest::rawWriter);
            check("UDP raw clean with delayed and reordered final DATA",()->raw(2301,0,0,8,1,true));
            check("UDP raw all loss: no retransmission; empty output MISMATCH",()->raw(2301,1,0,0,0,false));
            check("UDP raw all corruption: no retransmission; MISMATCH",()->raw(2301,0,1,0,0,false));
            check("UDP raw empty file MATCH",()->raw(0,0,0,0,0,true));
            check("UDP reliable ACK, duplicate and out-of-order rejection", Stage23SelfTest::reliablePackets);
            check("UDP Stop-and-Wait receiver with loss and corruption (test sender)",Stage23SelfTest::reliableFaults);
            check("UDP reliable zero-byte file", Stage23SelfTest::emptyReliable);
            check("UDP raw large sample with loss, no data ACK or retry",()->raw(512000,.1,0,1,0,false));
            check("UDP raw no data ACK and repeated session",Stage23SelfTest::rawNoAck);
            check("UDP lost receiver => bounded error",Stage23SelfTest::offline);
            System.out.println("PASS "+count+"/13 stage 2+3 tests");
        }finally{try(var files=Files.walk(root)){for(Path p:files.sorted(Comparator.reverseOrder()).toArray(Path[]::new))Files.deleteIfExists(p);}}
    }
    static void metadata() throws Exception{
        var m=new TransferProtocol.Metadata("raw","نام.bin",2001,10);var r=TransferProtocol.Metadata.decode(m.encode());
        ok(r.filename.equals(m.filename)&&r.mode.equals(m.mode)&&r.size==2001&&r.returnDelayMs==10,"metadata roundtrip");
        boolean rejected=false;try{new TransferProtocol.Metadata("raw","../x",1,0);}catch(IllegalArgumentException e){rejected=true;}ok(rejected,"path traversal");
        ok(r.chunkLength(2)==1&&r.chunkLength(3)==-1,"last length");
    }
    static byte[] data(int n){byte[] b=new byte[n];new Random(97).nextBytes(b);return b;}
    static Path source(String name,int size)throws Exception{Path p=root.resolve(name);Files.write(p,data(size));return p;}
    static void writer()throws Exception{
        Path src=source("writer.bin",2010);byte[] b=Files.readAllBytes(src);
        try(FileReceiver r=new FileReceiver(root,new TransferProtocol.Metadata("stop_and_wait","writer.bin",b.length,0))){
            ok(!r.accept(1,Arrays.copyOfRange(b,1000,2000)),"out of order");
            ok(r.accept(0,Arrays.copyOfRange(b,0,1000)),"first");ok(!r.accept(0,Arrays.copyOfRange(b,0,1000)),"duplicate");
            boolean early=false;try{r.finish();}catch(IOException e){early=true;}ok(early,"incomplete finish rejected");
            ok(r.accept(1,Arrays.copyOfRange(b,1000,2000)),"second");ok(!r.accept(2,new byte[9]),"short chunk");
            ok(r.accept(2,Arrays.copyOfRange(b,2000,2010)),"final");ok(r.finish().matches(src),"hash");ok(r.finish().matches(src),"repeat report");
        }
    }
    static void rawWriter()throws Exception{
        byte[] b=data(2010);try(FileReceiver r=new FileReceiver(root,new TransferProtocol.Metadata("raw","raw-writer.bin",2010,0))){
            ok(r.accept(2,Arrays.copyOfRange(b,2000,2010)),"last first");ok(r.accept(0,Arrays.copyOfRange(b,0,1000)),"first");ok(!r.accept(0,Arrays.copyOfRange(b,0,1000)),"duplicate");
            ok(r.finish().bytes==1010,"no filler");byte[] expected=new byte[1010];System.arraycopy(b,0,expected,0,1000);System.arraycopy(b,2000,expected,1000,10);
            ok(Arrays.equals(expected,Files.readAllBytes(root.resolve("recv_raw-writer.bin"))),"sorted and compacted");
        }
    }
    static class Running implements AutoCloseable{
        final MiniTcpReceiver r; final Thread t; final AtomicReference<Throwable> err=new AtomicReference<>();
        Running()throws Exception{r=new MiniTcpReceiver(0,new ChannelSimulator(0,0,0,null),root);t=new Thread(()->{try{r.serveForever();}catch(Throwable e){err.set(e);}});t.start();long end=System.nanoTime()+2_000_000_000L;while(r.getBoundPort()<0&&System.nanoTime()<end)Thread.sleep(5);ok(r.getBoundPort()>0,"bound");}
        MiniTcpSender sender(ChannelSimulator c){return new MiniTcpSender("127.0.0.1",r.getBoundPort(),c,5,500);}
        public void close()throws Exception{r.stop();t.join(3000);ok(!t.isAlive(),"receiver stopped");if(err.get()!=null)throw new AssertionError(err.get());}
    }
    static void raw(int size,double loss,double corruption,int delay,double reorder,boolean match)throws Exception{
        Path p=source("raw-"+count+".bin",size);
        try(Running r=new Running()){
            MiniTcpSender s=r.sender(new ChannelSimulator(1,delay,reorder,loss,corruption,11L));
            var report=s.sendRaw(p,delay);ok(report.matches(p)==match,"raw integrity");
            if(loss==1||corruption==1)ok(report.bytes==0,"all invalid data discarded");
            ok(Files.size(root.resolve("recv_"+p.getFileName()))==report.bytes,"actual size");
        }
    }
    static void reliablePackets()throws Exception{
        Path p=source("reliable.bin",2003);byte[] b=Files.readAllBytes(p);
        try(Running r=new Running()){
            MiniTcpSender s=r.sender(new ChannelSimulator(0,0,0,null));try{
                ok(s.connectThreeWayHandshake(),"connect");s.beginFile(p,"stop_and_wait",0);long first=s.getCurrentSeq();
                // Out-of-order packet must not advance the ACK.
                s.sendDataOnce(TransferProtocol.add(first,1),Arrays.copyOfRange(b,1000,2000));ok(s.receiveDataAck(300)==first,"out-of-order ACK");
                s.sendDataOnce(first,Arrays.copyOfRange(b,0,1000));long next=TransferProtocol.add(first,1);ok(s.receiveDataAck(300)==next,"first ACK");ok(s.advanceAfterAck(next),"advance");
                s.sendDataOnce(first,Arrays.copyOfRange(b,0,1000));ok(s.receiveDataAck(300)==next,"duplicate ACK unchanged");
                s.sendDataOnce(next,Arrays.copyOfRange(b,1000,2000));ok(s.advanceAfterAck(s.receiveDataAck(300)),"second");
                s.sendDataOnce(s.getCurrentSeq(),Arrays.copyOfRange(b,2000,2003));ok(s.advanceAfterAck(s.receiveDataAck(300)),"last");
                var report=s.finishFile();ok(report.matches(p),"file intact");s.closeGracefully(50);
            }finally{s.abort();}
        }
    }
    static void reliableFaults()throws Exception{
        Path p=source("faults.bin",15005);byte[] b=Files.readAllBytes(p);
        try(Running r=new Running()){
            MiniTcpSender s=r.sender(new ChannelSimulator(1,5,0,.25,.25,17L));try{
                ok(s.connectThreeWayHandshake(),"connect");s.beginFile(p,"stop_and_wait",5);int retries=0;
                for(int pos=0;pos<b.length;pos+=1000){byte[] chunk=Arrays.copyOfRange(b,pos,Math.min(pos+1000,b.length));boolean done=false;
                    for(int attempt=0;attempt<30&&!done;attempt++){s.sendDataOnce(s.getCurrentSeq(),chunk);Long ack=s.receiveDataAck(100);if(ack!=null)done=s.advanceAfterAck(ack);if(!done)retries++;}
                    ok(done,"test harness retransmission succeeded");}
                ok(retries>0,"fault actually exercised");ok(s.finishFile().matches(p),"recovered file");s.closeGracefully(60);
            }finally{s.abort();}
        }
    }
    static void emptyReliable()throws Exception{Path p=source("empty.bin",0);try(Running r=new Running()){MiniTcpSender s=r.sender(new ChannelSimulator(0,0,0,null));try{ok(s.connectThreeWayHandshake(),"connect");s.beginFile(p,"stop_and_wait",0);ok(s.finishFile().matches(p),"empty");s.closeGracefully(50);}finally{s.abort();}}}
    static void rawNoAck()throws Exception{
        Path p=source("raw-noack.bin",3);
        try(Running r=new Running()){
            MiniTcpSender s=r.sender(new ChannelSimulator(0,0,0,null));
            try{ok(s.connectThreeWayHandshake(),"connect");s.beginFile(p,"raw",0);s.sendDataOnce(s.getCurrentSeq(),Files.readAllBytes(p));ok(s.receiveDataAck(100)==null,"raw must not ACK data");ok(s.finishFile().matches(p),"raw report");s.closeGracefully(50);}finally{s.abort();}
            MiniTcpSender next=r.sender(new ChannelSimulator(0,0,0,null));ok(next.sendRaw(p,0).matches(p),"second transfer");
        }
    }
    static void offline()throws Exception{int port;try(DatagramSocket d=new DatagramSocket(0)){port=d.getLocalPort();}MiniTcpSender s=new MiniTcpSender("127.0.0.1",port,new ChannelSimulator(0,0,0,null),2,80);long now=System.nanoTime();try{ok(!s.connectThreeWayHandshake(),"failure");ok(System.nanoTime()-now<2_000_000_000L,"bounded");}finally{s.abort();}}
}
