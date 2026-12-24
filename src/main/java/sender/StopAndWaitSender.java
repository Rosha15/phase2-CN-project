package sender;

import channel.ChannelSimulator;
import packet.ChecksumUtil;
import packet.Flags;
import packet.MiniTcpPacket;
import transfer.TransferProtocol;

import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.util.Arrays;

public class StopAndWaitSender {
    public static final int DEFAULT_MSS = 1000;

    private final DatagramSocket socket;
    private final InetSocketAddress receiverAddress;
    private final ChannelSimulator channel;
    private final int mss;
    private final int maxRetriesPerSegment;
    private final GbnRto timing;
    private final MiniTcpSender transport;

    /** Original standalone, byte-oriented Stop-and-Wait API. */
    public StopAndWaitSender(DatagramSocket socket, InetSocketAddress receiverAddress,
                             ChannelSimulator channel, int mss, int maxRetriesPerSegment,
                             RttEstimator rttEstimator) {
        this.socket=socket;
        this.receiverAddress=receiverAddress;
        this.channel=channel;
        this.mss=mss>0?mss:DEFAULT_MSS;
        this.maxRetriesPerSegment=Math.max(1,maxRetriesPerSegment);
        final RttEstimator est=rttEstimator!=null?rttEstimator:new RttEstimator();
        this.timing=new GbnRto(){
            public int timeoutMs(){return (int)est.getRtoMs();}
            public void onSample(double ms){est.recordSample(ms);}
            public void onTimeout(){}
            public double estimatedRttMs(){return est.getEstRttMs();}
        };
        this.transport=null;
    }

    /** Stage 6 integration: the main protocol uses segment-index sequence numbers. */
    public StopAndWaitSender(MiniTcpSender transport, int maxRetriesPerSegment,GbnRto timing){
        this.transport=java.util.Objects.requireNonNull(transport);
        this.timing=java.util.Objects.requireNonNull(timing);
        this.maxRetriesPerSegment=Math.max(1,maxRetriesPerSegment);
        this.mss=TransferProtocol.MSS;
        this.socket=null;this.receiverAddress=null;this.channel=null;
    }

    public StopAndWaitTransferResult sendFileStopAndWait(byte[] fileBytes,long initialSeq,long currentAckNum)throws Exception{
        if(transport!=null)throw new IllegalStateException("Use sendFileStopAndWait(Path,int) for the main protocol");
        try(InputStream input=new ByteArrayInputStream(fileBytes)){
            return sendChunks(input,initialSeq,currentAckNum);
        }
    }

    /** Complete real file transfer, using the same Stop-and-Wait data loop and original RTT estimator. */
    public TransferProtocol.Report sendFileStopAndWait(Path path,int delayMs)throws Exception{
        if(transport==null)throw new IllegalStateException("Integrated transport required");
        try{
            if(!transport.connectThreeWayHandshake())throw new SocketTimeoutException("Handshake failed");
            transport.beginFile(path,TransferProtocol.STOP_AND_WAIT,delayMs);
            StopAndWaitTransferResult result;
            try(InputStream input=Files.newInputStream(path)){
                result=sendChunks(input,transport.getCurrentSeq(),transport.getExpectedAck());
            }
            if(!result.success)throw new SocketTimeoutException("Stop-and-Wait made no progress");
            TransferProtocol.Report report=transport.finishFile();
            transport.closeGracefully(timing.timeoutMs());
            return report;
        }finally{transport.abort();}
    }

    private StopAndWaitTransferResult sendChunks(InputStream input,long initialSeq,long currentAckNum)throws Exception{
        long started=System.nanoTime(),seq=initialSeq&0xFFFFFFFFL;
        long uniqueBytes=0,wireDataBytes=0;
        int packetsSent=0,retransmissions=0,timeouts=0;
        byte[] chunk;
        while((chunk=input.readNBytes(mss)).length>0){
            int len=chunk.length;
            if (transport != null) transport.awaitWindow(len);
            long expected=TransferProtocol.add(seq,transport==null?len:1);
            boolean acknowledged=false;
            long firstSend=0;
            byte[] wire=transport==null?new MiniTcpPacket(seq,currentAckNum,Flags.DATA,65535,chunk).toBytes():null;
            for(int attempt=0;attempt<=maxRetriesPerSegment&&!acknowledged;attempt++){
                if(attempt==0)firstSend=System.nanoTime();
                else{retransmissions++;System.out.println("[RETRANSMIT] Seq #"+seq);}
                if(transport!=null)transport.sendDataOnce(seq,chunk,attempt>0);
                else channel.sendAsync(socket,wire,receiverAddress);
                packetsSent++;wireDataBytes+=len;
                long rtoMs=timing.timeoutMs();
                long deadline=System.nanoTime()+rtoMs*1_000_000L;
                while(System.nanoTime()<deadline){
                    int remain=(int)Math.max(1L,(deadline-System.nanoTime()+999_999L)/1_000_000L);
                    Long ack=transport!=null?transport.receiveDataAck(remain):readStandaloneAck(remain);
                    if(ack==null)break;
                    if(ack==expected&&(transport==null||transport.advanceAfterAck(ack))){
                        if(attempt==0)timing.onSample((System.nanoTime()-firstSend)/1_000_000.0);
                        timing.onProgress();
                        acknowledged=true;uniqueBytes+=len;seq=expected;
                        System.out.println("[ACK] Seq #"+ack+" confirmed");break;
                    }
                }
                if(!acknowledged){
                    timeouts++;
                    if(transport!=null)transport.recordDataTimeout();
                    timing.onTimeout();
                    System.out.println("[TIMEOUT] Seq #"+seq+" (RTO = "+rtoMs+" ms)");
                }
            }
            if(!acknowledged)return result(false,uniqueBytes,wireDataBytes,packetsSent,retransmissions,timeouts,started);
        }
        return result(true,uniqueBytes,wireDataBytes,packetsSent,retransmissions,timeouts,started);
    }

    private Long readStandaloneAck(int remainingMs)throws IOException{
        long deadline=System.nanoTime()+remainingMs*1_000_000L;
        while(System.nanoTime()<deadline){
            socket.setSoTimeout((int)Math.max(1L,(deadline-System.nanoTime()+999_999L)/1_000_000L));
            DatagramPacket p=new DatagramPacket(new byte[4096],4096);
            try{socket.receive(p);}catch(SocketTimeoutException expired){return null;}
            if(!receiverAddress.equals(p.getSocketAddress()))continue;
            byte[] raw=Arrays.copyOfRange(p.getData(),p.getOffset(),p.getOffset()+p.getLength());
            if(!ChecksumUtil.isValid(raw))continue;
            try{
                MiniTcpPacket ack=MiniTcpPacket.fromBytes(raw);
                if(ack.hasFlag(Flags.ACK)&&ack.getPayloadLen()==0)return ack.getAckNum();
            }catch(IllegalArgumentException ignored){}
        }
        return null;
    }
    private StopAndWaitTransferResult result(boolean ok,long unique,long bytes,int packets,int retries,int timeouts,long started){
        return new StopAndWaitTransferResult(ok,unique,bytes,packets,retries,timeouts,
                (System.nanoTime()-started)/1e9,timing.estimatedRttMs(),timing.timeoutMs());
    }
}
