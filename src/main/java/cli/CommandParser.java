package cli;

import transfer.TransferProtocol;
import java.io.*;
import java.nio.file.*;
import java.util.*;

public final class CommandParser {
    public enum Kind { SEND, PLOT, EXIT, COMPARE_CC, COMPARE_SR, DASHBOARD_ON, DASHBOARD_OFF }
    public static final class Command {
        public final Kind kind;
        public final SendCommand send;
        private Command(Kind kind, SendCommand send) { this.kind=kind;this.send=send; }
    }
    public static final class InvalidInput extends Exception {
        public final String filename;
        InvalidInput(String filename,String reason) { super(reason);this.filename=filename; }
    }
    private CommandParser() {}
    public static Command parse(String line) throws InvalidInput {
        List<String> tokens=tokenize(line);
        if(tokens.size()==1 && tokens.get(0).equals("plot")) return new Command(Kind.PLOT,null);
        if(tokens.size()==1 && tokens.get(0).equals("exit")) return new Command(Kind.EXIT,null);
        if (tokens.size() == 2 && tokens.get(0).equals("dashboard")) {
            if (tokens.get(1).equals("on")) return new Command(Kind.DASHBOARD_ON, null);
            if (tokens.get(1).equals("off")) return new Command(Kind.DASHBOARD_OFF, null);
        }
        if (tokens.size() == 4 && (tokens.get(0).equals("compare_cc") || tokens.get(0).equals("compare_sr"))) {
            boolean cc = tokens.get(0).equals("compare_cc");
            String name = tokens.get(1);
            // Reuse the same validation for file, loss and delay as send.
            SendCommand validated = parse("send \"" + name + "\" gbn "
                    + tokens.get(2) + " 0 " + tokens.get(3) + " 0").send;
            return new Command(cc ? Kind.COMPARE_CC : Kind.COMPARE_SR, validated);
        }
        String filename=tokens.size()>1&&tokens.get(0).equals("send")?tokens.get(1):"-";
        if(tokens.size()!=7 || !tokens.get(0).equals("send"))
            throw new InvalidInput(filename,"Expected: send <file> <mode> <loss> <corrupt> <delay_ms> <reorder>, plot, compare_cc, compare_sr, dashboard on/off, or exit");
        try {
            Path file=Paths.get(filename);
            String mode=tokens.get(2);
            if(!mode.equals(TransferProtocol.RAW)&&!mode.equals(TransferProtocol.STOP_AND_WAIT)&&!mode.equals(TransferProtocol.GBN)&&!mode.equals(TransferProtocol.SR))
                throw new IllegalArgumentException("Invalid mode");
            double loss=probability(tokens.get(3)), corrupt=probability(tokens.get(4)), reorder=probability(tokens.get(6));
            int delay=Integer.parseInt(tokens.get(5));
            if(delay<0 || delay>60000)throw new IllegalArgumentException("Delay must be in 0..60000 ms (wire contract)");
            if (!Files.isRegularFile(file)||!Files.isReadable(file))throw new IOException("Missing or unreadable file");
            try(InputStream ignored=Files.newInputStream(file)){}
            long size=Files.size(file);
            new TransferProtocol.Metadata(mode,file.getFileName().toString(),size,delay);
            return new Command(Kind.SEND,new SendCommand(file,size,mode,loss,corrupt,delay,reorder));
        }catch(IllegalArgumentException|IOException|SecurityException ex){
            throw new InvalidInput(filename,ex.getMessage()==null?"Invalid send arguments":ex.getMessage());
        }
    }
    private static double probability(String text) {
        double n=Double.parseDouble(text);
        if(!Double.isFinite(n)||n<0||n>1)throw new IllegalArgumentException("Probability must be in [0,1]");
        return n;
    }
     private static List<String> tokenize(String line)throws InvalidInput{
        List<String> result=new ArrayList<>();int i=0;
        while(i<line.length()){
            while(i<line.length()&&Character.isWhitespace(line.charAt(i)))i++;
            if(i==line.length()) break;
            char ch=line.charAt(i);
            if(ch=='"'||ch=='\''){
                char quote=ch;int start=++i;
                while(i<line.length()&&line.charAt(i)!=quote)i++;
                if(i==line.length())throw new InvalidInput("-","Unclosed quoted argument");
                result.add(line.substring(start,i++));
                if(i<line.length()&&!Character.isWhitespace(line.charAt(i)))throw new InvalidInput("-","Expected whitespace after quoted argument");
            }else{
                int start=i;
                while(i<line.length()&&!Character.isWhitespace(line.charAt(i)))i++;
                result.add(line.substring(start,i));
            }
        }
        return result;
    }
}
