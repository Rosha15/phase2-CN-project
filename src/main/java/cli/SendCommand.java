package cli;

import java.nio.file.Path;

public final class SendCommand {
    public final Path file;
    public final long size;
    public final String mode;
    public final double loss, corrupt, reorder;
    public final int delayMs;
    SendCommand(Path file, long size, String mode, double loss, double corrupt, int delayMs, double reorder) {
        this.file=file;this.size=size;this.mode=mode;this.loss=loss;this.corrupt=corrupt;this.delayMs=delayMs;this.reorder=reorder;
    }
    public SendCommand withMode(String newMode) { return new SendCommand(file,size,newMode,loss,corrupt,delayMs,reorder); }
    public String fileName() { return file.getFileName().toString(); }
}
