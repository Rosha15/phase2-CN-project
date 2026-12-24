package cli;

import channel.ChannelSimulator;
import congestion.CongestionController;
import congestion.RenoStateAdapter;
import congestion.TahoeController;
import visualization.TransferMonitor;
import sender.*;
import transfer.TransferProtocol;
import visualization.CwndHistory;
import java.nio.file.Path;

public class TransferRunner {
    private final String host;
    private final int port;
    private final int controlRetries;
    private final Integer controlTimeoutOverride;
    private final Long seed;
    public static final long COMPARISON_SEED = 2026L;
    private TransferMonitor monitor = TransferMonitor.NONE;
    public TransferRunner(String host,int port){this(host,port,5,null,null);}
    public TransferRunner(String host,int port,int retries,Integer timeoutOverride,Long seed){
        if(port<1||port>65535||retries<1||timeoutOverride!=null&&timeoutOverride<1)
            throw new IllegalArgumentException("Invalid destination or retry parameters");
        this.host=host;this.port=port;this.controlRetries=retries;this.controlTimeoutOverride=timeoutOverride;this.seed=seed;
    }
    protected ChannelSimulator newChannel(SendCommand cmd){
        return new ChannelSimulator(1,cmd.delayMs,cmd.reorder,cmd.loss,cmd.corrupt,seed);
    }
    protected GbnRto newRto(int delay){ return new RttEstimatorAdapter(new RttEstimator(),delay); }
    protected CongestionController newCongestionController(){return new RenoStateAdapter(new RenoState(1.0,16.0));}
    protected TransferProtocol.Report stopAndWait(MiniTcpSender sender,Path file,int delay,GbnRto rto)throws Exception{
        return new StopAndWaitSender(sender,15,rto).sendFileStopAndWait(file,delay);
    }
    public void setMonitor(TransferMonitor monitor) { this.monitor = monitor == null ? TransferMonitor.NONE : monitor; }

    public TransferResult run(SendCommand cmd) { return runTransfer(cmd, false, false); }

    /** Same initial fault decisions by logical segment and attempt for both runs. */
    public TransferResult runComparison(SendCommand cmd, boolean tahoe) {
        return runTransfer(cmd, tahoe, true);
    }

    private TransferResult runTransfer(SendCommand cmd, boolean tahoe, boolean comparison){
        MiniTcpSender sender=null;
        ChannelSimulator channel=null;
        GbnRto rto=null;
        final long started=System.nanoTime();
        try{
            channel = comparison
                    ? new ChannelSimulator(1, cmd.delayMs, cmd.reorder, cmd.loss, cmd.corrupt, COMPARISON_SEED, true)
                    : newChannel(cmd);
            int timeout=controlTimeoutOverride==null?Math.max(500,2*cmd.delayMs+500):controlTimeoutOverride;
            sender=new MiniTcpSender(host,port,channel,controlRetries,timeout);
            monitor.start(cmd.mode + (tahoe ? " / Tahoe" : cmd.mode.equals(TransferProtocol.GBN) ? " / Reno" : ""), sender.getStatistics());
            TransferProtocol.Report report;
            CwndHistory history=null;
            switch(cmd.mode){
                case TransferProtocol.RAW:
                    report=sender.sendRaw(cmd.file,cmd.delayMs);break;
                case TransferProtocol.STOP_AND_WAIT:
                    rto=newRto(cmd.delayMs);
                    report=stopAndWait(sender,cmd.file,cmd.delayMs,rto);break;
                case TransferProtocol.GBN:
                    rto=newRto(cmd.delayMs);
                    CongestionController controller = tahoe ? new TahoeController() : newCongestionController();
                    GbnTransferResult result = new GbnSender(sender, controller, rto, monitor).send(cmd.file,cmd.delayMs);
                    report=result.report;history=result.history;break;
                case TransferProtocol.SR:
                    rto = newRto(cmd.delayMs);
                    report = new SelectiveRepeatSender(sender, rto, monitor).send(cmd.file, cmd.delayMs);
                    break;
                default: throw new IllegalArgumentException("Invalid mode");
            }
            TransferStatistics s=sender.getStatistics();
            return TransferResult.success(cmd,s,report.bytes,report.matches(cmd.file),
                    estimated(s,rto),finalRto(s,rto),history);
        }catch(Exception ex){
            if(ex instanceof InterruptedException)Thread.currentThread().interrupt();
            TransferStatistics s=sender==null?null:sender.getStatistics();
            double duration=(System.nanoTime()-started)/1_000_000_000.0;
            return TransferResult.failure(cmd,s,duration,estimated(s,rto),finalRto(s,rto),
                    ex.getMessage()==null?ex.getClass().getSimpleName():ex.getMessage());
        }finally{
            monitor.end();
            if(sender!=null)sender.abort();
            else if(channel!=null)channel.flushAndShutdown();
        }
    }
    private static double estimated(TransferStatistics s,GbnRto rto){
        return s!=null&&s.packetsSent()>0&&rto!=null?rto.estimatedRttMs():Double.NaN;
    }
    private static double finalRto(TransferStatistics s,GbnRto rto){
        return s!=null&&s.packetsSent()>0&&rto!=null?rto.timeoutMs():Double.NaN;
    }
}
