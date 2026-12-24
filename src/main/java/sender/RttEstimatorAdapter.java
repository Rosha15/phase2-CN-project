package sender;

import java.util.Objects;

public final class RttEstimatorAdapter implements GbnRto {
    private final RttEstimator estimator;
    private final int minimum;
    private int backoff;
    private boolean sampled;
    public RttEstimatorAdapter(RttEstimator estimator,int oneWayDelayMs){
        this.estimator=Objects.requireNonNull(estimator);
        if(oneWayDelayMs<0||oneWayDelayMs>60000)throw new IllegalArgumentException("Invalid delay");
        minimum=Math.max(50,2*oneWayDelayMs+20);
    }
    public int timeoutMs(){return (int)Math.max(Math.max(minimum,estimator.getRtoMs()),backoff);}
    public void onSample(double ms){
        if(!Double.isFinite(ms)||ms<0)return;
        estimator.recordSample(ms);sampled=true;backoff=0;
    }
    public double estimatedRttMs(){return sampled?estimator.getEstRttMs():Double.NaN;}
    public void onProgress(){backoff=0;}
    public void onTimeout(){
        backoff=(int)Math.min(Math.max(2000L,minimum*4L),2L*timeoutMs());
    }
}
