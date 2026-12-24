package demo;

import cli.ReceiverMain;
import cli.SenderMain;
import java.util.Arrays;

public final class Stage45Demo {
    private Stage45Demo() {}
    public static void main(String[] args) {
        if(args.length>0 && args[0].equals("receiver")) {
            ReceiverMain.main(Arrays.copyOfRange(args,1,args.length));
        } else if(args.length>0 && args[0].equals("sender")) {
            SenderMain.main(Arrays.copyOfRange(args,1,args.length));
        } else {
            System.out.println("Usage: receiver [port] [output-directory] | sender [host] [port]");
        }
    }
}
