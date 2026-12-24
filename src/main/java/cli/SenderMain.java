package cli;

import java.util.Scanner;

public final class SenderMain {
    public static void main(String[] args) {
        try {
            if(args.length>3)throw new IllegalArgumentException("Usage: SenderMain [host] [port] [seed]");
            String host=args.length==0?"127.0.0.1":args[0];
            int port=args.length<=1?9000:Integer.parseInt(args[1]);
            try(Scanner input=new Scanner(System.in)){
                new SenderConsole(new TransferRunner(host,port,5,null,args.length==3 ? Long.parseLong(args[2]) : null)).run(input,System.out);
            }
        }catch(IllegalArgumentException ex){System.out.println("Status: INVALID_INPUT");System.out.println("[ERROR] "+ex.getMessage());}
    }
}
