package receiver;

import transfer.TransferProtocol;
import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Person 2 stage 3: write reliable chunks once; assemble raw chunks in sequence order. */
public final class FileReceiver implements AutoCloseable {
    private final TransferProtocol.Metadata meta;
    private final Path temp, destination;
    private final RandomAccessFile file;
    private final NavigableSet<Long> rawIndexes = new TreeSet<>();
    private long nextIndex;
    private boolean finished;
    private TransferProtocol.Report report;
    public FileReceiver(Path directory, TransferProtocol.Metadata meta) throws IOException {
        this.meta = meta;
        Files.createDirectories(directory);
        destination = directory.resolve("recv_" + meta.filename);
        temp = Files.createTempFile(directory, ".minitcp-", ".part");
        try { file = new RandomAccessFile(temp.toFile(), "rw"); }
        catch (IOException e) { Files.deleteIfExists(temp); throw e; }
    }
    public boolean isRaw() { return TransferProtocol.RAW.equals(meta.mode); }
    public long totalChunks() { return TransferProtocol.chunks(meta.size); }
    public int returnDelayMs() { return meta.returnDelayMs; }
    public boolean isFinished() { return finished; }
    public long nextIndex() { return nextIndex; }
    public boolean accept(long index, byte[] payload) throws IOException {
        if (finished || meta.chunkLength(index) != payload.length) return false;
        if (isRaw()) {
            if (rawIndexes.contains(index)) return false;
            file.seek(index * TransferProtocol.MSS); file.write(payload); rawIndexes.add(index);
        } else {
            if (index != nextIndex) return false;
            file.write(payload); nextIndex++;
        }
        return true;
    }
    /** Raw gaps are omitted, not filled with zero bytes. */
    public TransferProtocol.Report finish() throws IOException {
        if (finished) return report;
        if (!isRaw() && nextIndex != totalChunks()) throw new IOException("Reliable transfer incomplete");
        if (isRaw()) {
            long writeOffset = 0;
            byte[] buf = new byte[TransferProtocol.MSS];
            for (long index : rawIndexes) {
                int n = meta.chunkLength(index);
                file.seek(index * TransferProtocol.MSS); file.readFully(buf, 0, n);
                file.seek(writeOffset); file.write(buf, 0, n); writeOffset += n;
            }
            file.setLength(writeOffset);
        }
        file.close();
        Files.move(temp, destination, StandardCopyOption.REPLACE_EXISTING);
        report = new TransferProtocol.Report(Files.size(destination), TransferProtocol.sha256(destination));
        finished = true;
        System.out.println("Saved " + destination.getFileName() + " (" + report.bytes + " bytes)." );
        return report;
    }
    @Override public void close() throws IOException { try { file.close(); } finally { Files.deleteIfExists(temp); } }
}
