package cli;

import visualization.CwndHistory;
import visualization.CwndPlotter;
import java.io.PrintStream;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Scanner;

public final class SenderConsole {
    private final TransferRunner runner;
    private final Path plotFile;
    private CwndHistory latest;
    public SenderConsole(TransferRunner runner){this(runner,Paths.get("cwnd_plot.png"));}
    public SenderConsole(TransferRunner runner,Path plotFile){this.runner=runner;this.plotFile=plotFile;}
    public void run(Scanner input,PrintStream out){
        out.println("Mini-TCP Sender ready.");
        while(true){
            out.print("Enter command: ");out.flush();
            if(!input.hasNextLine())return;
            CommandParser.Command command;
            try{command=CommandParser.parse(input.nextLine());}
            catch(CommandParser.InvalidInput ex){
                TransferResult.invalid(ex.filename,ex.getMessage()).print(out);continue;
            }
            if(command.kind==CommandParser.Kind.EXIT){out.println("Bye.");return;}
            if(command.kind==CommandParser.Kind.PLOT){
                if(latest==null){out.println("Status: INVALID_INPUT");out.println("[ERROR] No congestion history for latest transfer");continue;}
                try{CwndPlotter.save(latest,plotFile);out.println("Congestion control chart saved to "+plotFile.getFileName());}
                catch(Exception ex){out.println("Status: CONNECTION_ERROR");out.println("[ERROR] Unable to save plot: "+ex.getMessage());}
                continue;
            }
            latest=null;
            TransferResult result=runner.run(command.send);
            if(result.status==TransferResult.Status.OK)latest=result.history;
            result.print(out);
        }
    }
}
