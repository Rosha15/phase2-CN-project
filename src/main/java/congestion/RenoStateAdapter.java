package congestion;

import sender.RenoState;
import transfer.TransferProtocol;
import java.util.Objects;

public final class RenoStateAdapter implements CongestionController {
    private final RenoState reno;
    public RenoStateAdapter(RenoState reno){this.reno=Objects.requireNonNull(reno);}
    public double cwndBytes(){return reno.getCwndSegments()*TransferProtocol.MSS;}
    public double ssthreshBytes(){return reno.getSsthreshSegments()*TransferProtocol.MSS;}
    public void onNewAck(long ack,int newlyAcked){reno.onNewAck(ack,newlyAcked,true);}
    public void onDuplicateAck(long ack,long high,int count,boolean fastTriggered){
        reno.onDuplicateAck(ack,high);
    }
    public void onTimeout(long high){reno.onTimeout(high);}
    public void onNewAck(){reno.onNewAck(0,1,true);}
    public void onTripleDuplicateAck(){for(int i=0;i<3;i++)reno.onDuplicateAck(0,0);}
    public void onAdditionalDuplicateAck(){reno.onDuplicateAck(0,0);}
    public void onTimeout(){reno.onTimeout(0);}
}
