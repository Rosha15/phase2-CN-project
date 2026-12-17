package channel;

import packet.Flags;
import java.net.*;
import java.util.Random;
import java.util.concurrent.*;

/** A bounded asynchronous channel. Only DATA can be lost, corrupted or reordered. */
public class ChannelSimulator {
    private final double delayProb, reorderProb;
    private final int delayMs;
    private final Random random;
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
    private final LossCorruptionSimulator dataFaults;
    private Pending held;
    private int pending;
    private boolean closed;
    private static final class Pending {
        final DatagramSocket socket; final byte[] bytes; final SocketAddress target;
        final long delay;
        Pending(DatagramSocket socket, byte[] bytes, SocketAddress target, long delay) {
            this.socket=socket; this.bytes=bytes; this.target=target; this.delay=delay;
        }
    }
    public ChannelSimulator(double delayProb,int delayMs,double reorderProb,Long seed) {
        this(delayProb,delayMs,reorderProb,0,0,seed);
    }
    public ChannelSimulator(double delayProb,int delayMs,double reorderProb,double lossProb,double corruptProb,Long seed) {
        this.dataFaults = new LossCorruptionSimulator(lossProb,corruptProb,seed);
        if (!Double.isFinite(delayProb)||delayProb<0||delayProb>1||!Double.isFinite(reorderProb)||reorderProb<0||reorderProb>1||delayMs<0)
            throw new IllegalArgumentException("Invalid channel parameters");
        this.delayProb=delayProb; this.delayMs=delayMs; this.reorderProb=reorderProb;
        this.random=seed==null?new Random():new Random(seed);
    }
    public void sendAsync(DatagramSocket socket,byte[] bytes,SocketAddress destination) { sendAsync(socket,bytes,destination,0); }
    /** additionalDelay is the receiver's negotiated return-path delay. */
    public synchronized void sendAsync(DatagramSocket socket,byte[] bytes,SocketAddress destination,int additionalDelay) {
        if(closed) throw new IllegalStateException("Channel closed");
        LossCorruptionSimulator.Result fault=dataFaults.apply(bytes);
        boolean data=(bytes[8]&Flags.DATA)!=0;
        if(fault.isDropped()){ System.out.println("[LOSS] DATA datagram dropped by channel"); return; }
        if(fault.isCorrupted()) System.out.println("[CORRUPT] DATA bit flipped after checksum");
        long delay=additionalDelay+(delayMs>0&&random.nextDouble()<delayProb?delayMs:0L);
        Pending next=new Pending(socket,fault.getBytes(),destination,delay);
        if(data && held!=null){
            Pending old=held; held=null;
            schedule(next,next.delay);
            schedule(old,Math.max(next.delay+1,old.delay));
            pending--; notifyAll(); // held reservation replaced by scheduled delivery
        }else if(data && reorderProb>0 && random.nextDouble()<reorderProb){
            held=next; pending++;
            System.out.println("[REORDER] DATA held for bounded reordering");
            scheduler.schedule(()->release(next),Math.max(15L,delayMs),TimeUnit.MILLISECONDS);
        }else schedule(next,next.delay);
    }
    private synchronized void release(Pending item){
        if(held==item){ held=null; schedule(item,item.delay); pending--; notifyAll(); }
    }
    private void schedule(Pending item,long delay){
        pending++;
        if(delay==0){ deliver(item); return; }
        scheduler.schedule(()->deliver(item),delay,TimeUnit.MILLISECONDS);
    }
    private void deliver(Pending item){
        try{ if(!item.socket.isClosed()) item.socket.send(new DatagramPacket(item.bytes,item.bytes.length,item.target)); }
        catch(Exception e){ System.err.println("[CHANNEL] Send failed: "+e.getMessage()); }
        finally{ synchronized(this){pending--; notifyAll();} }
    }
    public synchronized boolean awaitIdle(long timeoutMs) throws InterruptedException {
        long until=System.nanoTime()+timeoutMs*1_000_000L;
        while(pending>0){ long remain=until-System.nanoTime(); if(remain<=0)return false; TimeUnit.NANOSECONDS.timedWait(this,remain); }
        return true;
    }
    public void flushAndShutdown(){
        try{ awaitIdle(2000); }catch(InterruptedException e){Thread.currentThread().interrupt();}
        synchronized(this){closed=true; scheduler.shutdownNow();}
    }
}
