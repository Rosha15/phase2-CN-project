package visualization;

import transfer.TransferProtocol;
import java.awt.*;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.*;
import java.util.List;
import java.util.Locale;
import javax.imageio.ImageIO;

/** Person 2 stage 5: real measured congestion history as a standalone PNG. */
public final class CwndPlotter {
    private static final Color BLUE = new Color(32, 90, 160);
    private static final Color ORANGE = new Color(189, 89, 15);
    private static final Color RED = new Color(180, 39, 49);
    private CwndPlotter() {}
    public static void save(CwndHistory history, Path target) throws IOException {
        List<CwndHistory.Sample> points = history.snapshot();
        if (points.isEmpty()) throw new IllegalArgumentException("No GBN congestion history. Run a GBN transfer first.");
        int w=1100, h=620, left=90, right=w-55, top=92, bottom=h-100;
        double maxX=Math.max(1,points.get(points.size()-1).timeMs);
        double maxY=1;
        for (CwndHistory.Sample s: points)
            maxY=Math.max(maxY, Math.max(s.cwndBytes,s.ssthreshBytes)/TransferProtocol.MSS);
        double yStep = Math.max(1, Math.ceil(maxY/6.0));
        maxY = yStep * 6;
        BufferedImage img = new BufferedImage(w,h,BufferedImage.TYPE_INT_RGB);
        Graphics2D g=img.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING,RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(Color.WHITE);g.fillRect(0,0,w,h);
            g.setFont(new Font("SansSerif",Font.BOLD,25));g.setColor(new Color(24,35,51));
            g.drawString("Mini-TCP | Congestion control",left,43);
            g.setFont(new Font("SansSerif",Font.PLAIN,14));
            g.drawString("Actual GBN window and threshold during the latest transfer",left,65);
            g.setFont(new Font("SansSerif",Font.PLAIN,13));
            for(int i=0;i<=6;i++){
                int y=bottom-(bottom-top)*i/6;
                g.setColor(new Color(225,230,237));g.drawLine(left,y,right,y);
                g.setColor(Color.DARK_GRAY);g.drawString(String.format(Locale.ROOT,"%.0f",i*yStep),left-41,y+4);
            }
            for(int i=0;i<=5;i++){
                int x=left+(right-left)*i/5;
                g.setColor(new Color(225,230,237));g.drawLine(x,top,x,bottom);
                g.setColor(Color.DARK_GRAY);
                double secondsAtTick = (maxX / 1000.0) * i / 5.0;
                g.drawString(String.format(Locale.ROOT, "%.2f", secondsAtTick), x - 14, bottom + 23);
            }
            g.setColor(Color.DARK_GRAY);g.drawLine(left,top,left,bottom);g.drawLine(left,bottom,right,bottom);
            g.drawString("Time (seconds)",(left+right)/2-45,bottom+49);
            g.rotate(-Math.PI/2); g.drawString("Window (MSS)",-(top+bottom)/2-45,25);g.rotate(Math.PI/2);
            // Steps reflect state between events; no invented intermediate samples.
            drawLine(g,points,left,right,top,bottom,maxX,maxY,false);
            drawLine(g,points,left,right,top,bottom,maxX,maxY,true);
            for(CwndHistory.Sample s:points){
                int x=x(s.timeMs,maxX,left,right), y=y(s.cwndBytes,maxY,top,bottom);
                if(s.event==CwndHistory.Event.TIMEOUT){g.setColor(RED);g.fillOval(x-4,y-4,9,9);}
                else if(s.event==CwndHistory.Event.FAST_RTX){g.setColor(RED);g.fillPolygon(new int[]{x,x-6,x+6},new int[]{y-7,y+5,y+5},3);}
            }
            g.setStroke(new BasicStroke(3));g.setColor(BLUE);g.drawLine(left,bottom+77,left+30,bottom+77);
            g.setColor(Color.DARK_GRAY);g.drawString("cwnd",left+36,bottom+82);
            g.setColor(ORANGE);g.drawLine(left+135,bottom+77,left+165,bottom+77);
            g.setColor(Color.DARK_GRAY);g.drawString("ssthresh",left+171,bottom+82);
            g.setColor(RED);g.fillOval(left+277,bottom+72,9,9);g.setColor(Color.DARK_GRAY);g.drawString("Timeout",left+293,bottom+82);
            g.setColor(RED);int lx=left+425,ly=bottom+77;g.fillPolygon(new int[]{lx,lx-6,lx+6},new int[]{ly-7,ly+5,ly+5},3);
            g.setColor(Color.DARK_GRAY);g.drawString("Fast retransmit",lx+12,bottom+82);
        } finally { g.dispose(); }
        if (!ImageIO.write(img,"png",target.toFile())) throw new IOException("PNG writer not available");
    }
    private static int x(double t,double max,int l,int r){return l+(int)Math.round(t/max*(r-l));}
    private static int y(double bytes,double max,int t,int b){return b-(int)Math.round(bytes/TransferProtocol.MSS/max*(b-t));}
    private static void drawLine(Graphics2D g,List<CwndHistory.Sample> p,int l,int r,int t,int b,
                                 double maxX,double maxY,boolean threshold){
        Path2D line=new Path2D.Double();boolean first=true;int py=0;
        for(CwndHistory.Sample s:p){
            int px=x(s.timeMs,maxX,l,r), yy=y(threshold?s.ssthreshBytes:s.cwndBytes,maxY,t,b);
            if(first){line.moveTo(px,yy);first=false;}else{line.lineTo(px,py);line.lineTo(px,yy);}py=yy;
        }
        g.setColor(threshold?ORANGE:BLUE);
        g.setStroke(threshold?new BasicStroke(2.2f,BasicStroke.CAP_BUTT,BasicStroke.JOIN_ROUND,10,new float[]{7,5},0):new BasicStroke(2.5f));
        g.draw(line);
        if(p.size()==1){CwndHistory.Sample s=p.get(0);int yy=y(threshold?s.ssthreshBytes:s.cwndBytes,maxY,t,b);g.fillOval(l-3,yy-3,7,7);}
    }
}
