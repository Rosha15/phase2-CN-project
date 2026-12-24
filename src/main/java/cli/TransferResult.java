package cli;

import sender.TransferStatistics;
import visualization.CwndHistory;
import java.io.PrintStream;
import java.util.Locale;

public final class TransferResult {
    public enum Status { OK, CONNECTION_ERROR, INVALID_INPUT }
    public final Status status;
    public final String mode, file, integrity, detail;
    public final long fileSize, packets, bytesAttempted, receivedBytes, retransmissions, fastRetransmits, timeouts, windowProbes, zeroWindowPauses;
    public final double completionSeconds, throughputKiB, goodputKiB, estRttMs, rtoMs;
    public final CwndHistory history;

    private TransferResult(Status status,String mode,String file,long fileSize,TransferStatistics stats,
                           long receivedBytes,double seconds,double estRttMs,double rtoMs,String integrity,
                           String detail,CwndHistory history) {
        this.status=status;this.mode=mode;this.file=file;this.fileSize=fileSize;
        this.packets=stats==null?-1:stats.packetsSent();this.bytesAttempted=stats==null?-1:stats.payloadBytesAttempted();
        this.retransmissions=stats==null?-1:stats.retransmissions();this.fastRetransmits=stats==null?-1:stats.fastRetransmits();
        this.timeouts=stats==null?-1:stats.timeouts();this.receivedBytes=receivedBytes;
        this.windowProbes=stats==null?-1:stats.windowProbes();
        this.zeroWindowPauses=stats==null?-1:stats.zeroWindowPauses();
        this.completionSeconds=seconds;
        this.throughputKiB=status==Status.OK&&seconds>0?bytesAttempted/1024.0/seconds:Double.NaN;
        this.goodputKiB=status==Status.OK&&seconds>0?receivedBytes/1024.0/seconds:Double.NaN;
        this.estRttMs=estRttMs;this.rtoMs=rtoMs;this.integrity=integrity;this.detail=detail;this.history=history;
    }
    static TransferResult success(SendCommand cmd,TransferStatistics s,long received,boolean match,double est,double rto,CwndHistory h){
        return new TransferResult(Status.OK,cmd.mode,cmd.fileName(),cmd.size,s,received,s.dataSeconds(),est,rto,
                match?"MATCH":"MISMATCH",null,h);
    }
    static TransferResult invalid(String file,String reason){
        return new TransferResult(Status.INVALID_INPUT,"-",file,-1,null,-1,Double.NaN,Double.NaN,Double.NaN,"-",reason,null);
    }
    static TransferResult failure(SendCommand cmd,TransferStatistics s,double elapsed,double est,double rto,String detail){
        return new TransferResult(Status.CONNECTION_ERROR,cmd.mode,cmd.fileName(),cmd.size,s,-1,elapsed,est,rto,"-",detail,null);
    }
    private static String measurement(double value,String unit){
        return Double.isFinite(value)?String.format(Locale.ROOT,"%.2f %s",value,unit):"-";
    }
    public void print(PrintStream out) {
        out.println("Mode: "+mode);
        out.println("Status: "+status);
        out.println("File: "+file+(fileSize<0?"":" ("+fileSize+" bytes)"));
        out.println("Packets Sent: "+(packets<0?"-":packets+" (Retransmissions: "+retransmissions+", FastRtx: "+fastRetransmits+", Timeouts: "+timeouts+")"));
        out.println("Completion Time: "+measurement(completionSeconds,"s"));
        out.println("Throughput: "+measurement(throughputKiB,"KiB/s")+" | Goodput: "+measurement(goodputKiB,"KiB/s"));
        out.println("Final EstRTT: "+measurement(estRttMs,"ms")+" | Final RTO: "+measurement(rtoMs,"ms"));
        out.println("Integrity: "+integrity);
        if(detail!=null)out.println("[ERROR] "+detail);
    }
}
