package receiver;

import transfer.TransferProtocol;
import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Stores only accepted data. Reliable modes share a bounded byte buffer. */
public final class FileReceiver implements AutoCloseable {
    private final TransferProtocol.Metadata meta;
    private final Path temp, destination;
    private final RandomAccessFile file;
    private final NavigableSet<Long> rawIndexes = new TreeSet<>();
    private final Map<Long, byte[]> reorderBuffer = new TreeMap<>();
    private final Queue<byte[]> writeQueue = new ArrayDeque<>();
    private final int capacity, readDelayMs;
    private int bufferedBytes;
    private long nextIndex, nextReadAt;
    private boolean finished;
    private TransferProtocol.Report report;

    public FileReceiver(Path directory, TransferProtocol.Metadata meta) throws IOException {
        this(directory, meta, 65535, 0);
    }

    public FileReceiver(Path directory, TransferProtocol.Metadata meta,
                        int capacity, int readDelayMs) throws IOException {
        if (capacity < TransferProtocol.MSS || readDelayMs < 0)
            throw new IllegalArgumentException("Invalid receiver buffer or read delay");
        this.meta = meta;
        this.capacity = capacity;
        this.readDelayMs = readDelayMs;
        Files.createDirectories(directory);
        destination = directory.resolve("recv_" + meta.filename);
        temp = Files.createTempFile(directory, ".minitcp-", ".part");
        try { file = new RandomAccessFile(temp.toFile(), "rw"); }
        catch (IOException e) { Files.deleteIfExists(temp); throw e; }
    }

    public boolean isRaw() { return TransferProtocol.RAW.equals(meta.mode); }
    public boolean isSr() { return TransferProtocol.SR.equals(meta.mode); }
    public long totalChunks() { return TransferProtocol.chunks(meta.size); }
    public int returnDelayMs() { return meta.returnDelayMs; }
    public boolean isFinished() { return finished; }
    public long nextIndex() { return nextIndex; }
    public int availableBytes() { return isRaw() ? capacity : capacity - bufferedBytes; }
    public int bufferedBytes() { return bufferedBytes; }
    public boolean hasAccepted(long index) {
        return index >= 0 && index < totalChunks()
                && (index < nextIndex || reorderBuffer.containsKey(index));
    }

    public boolean accept(long index, byte[] payload) throws IOException {
        if (finished || meta.chunkLength(index) != payload.length) return false;
        if (isRaw()) {
            if (rawIndexes.contains(index)) return false;
            file.seek(index * TransferProtocol.MSS);
            file.write(payload);
            rawIndexes.add(index);
            return true;
        }

        drainReady();
        if (hasAccepted(index) || (!isSr() && index != nextIndex)) return false;
        // SR always reserves room for the missing first segment, preventing deadlock.
        int reserve = index > nextIndex ? Math.max(0, meta.chunkLength(nextIndex)) : 0;
        if (payload.length + reserve > availableBytes()) return false;
        bufferedBytes += payload.length;
        if (index > nextIndex) {
            reorderBuffer.put(index, payload.clone());
            System.out.println("[SR_BUFFER] Buffered index " + index);
        } else {
            enqueue(payload.clone());
            nextIndex++;
            while (reorderBuffer.containsKey(nextIndex)) {
                enqueue(reorderBuffer.remove(nextIndex));
                nextIndex++;
            }
        }
        // In the default fast receiver, the application drains immediately.
        drainReady();
        return true;
    }

    private void enqueue(byte[] bytes) {
        if (writeQueue.isEmpty())
            nextReadAt = System.nanoTime() + readDelayMs * 1_000_000L;
        writeQueue.add(bytes);
    }

    /** Called by the receiver thread; a slow application consumes one segment per interval. */
    public void drainReady() throws IOException {
        if (finished || isRaw()) return;
        long now = System.nanoTime();
        while (!writeQueue.isEmpty() && now >= nextReadAt) {
            byte[] data = writeQueue.remove();
            file.write(data);
            bufferedBytes -= data.length;
            nextReadAt += readDelayMs * 1_000_000L;
        }
    }

    public boolean readyToFinish() throws IOException {
        drainReady();
        return isRaw() || (nextIndex == totalChunks() && bufferedBytes == 0);
    }

    public TransferProtocol.Report finish() throws IOException {
        if (finished) return report;
        if (!readyToFinish()) throw new IOException("Reliable transfer incomplete");
        if (isRaw()) {
            long writeOffset = 0;
            byte[] buf = new byte[TransferProtocol.MSS];
            for (long index : rawIndexes) {
                int n = meta.chunkLength(index);
                file.seek(index * TransferProtocol.MSS);
                file.readFully(buf, 0, n);
                file.seek(writeOffset);
                file.write(buf, 0, n);
                writeOffset += n;
            }
            file.setLength(writeOffset);
        }
        file.close();
        Files.move(temp, destination, StandardCopyOption.REPLACE_EXISTING);
        report = new TransferProtocol.Report(Files.size(destination), TransferProtocol.sha256(destination));
        finished = true;
        System.out.println("Saved " + destination.getFileName() + " (" + report.bytes + " bytes).");
        return report;
    }

    @Override public void close() throws IOException {
        try { file.close(); } finally { Files.deleteIfExists(temp); }
    }
}
