package transfer;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;

public final class TransferProtocol {
    public static final int MSS = 1000;
    public static final int META = 0x10, END = 0x20;
    public static final int PROBE = 0x40, SR_ACK = 0x80;
    // Control flag combination: cancel an unfinished session (not a DATA packet).
    public static final int ABORT = 0x44;
    public static final String RAW = "raw", STOP_AND_WAIT = "stop_and_wait", GBN = "gbn", SR = "sr";
    private TransferProtocol() {}
    public static long add(long seq, long n) { return (seq + n) & 0xFFFFFFFFL; }
    public static long distance(long from, long to) { return (to - from) & 0xFFFFFFFFL; }
    public static long chunks(long size) { return size / MSS + (size % MSS == 0 ? 0 : 1); }
    public static final class Metadata {
        public final String mode, filename;
        public final long size;

        public final int returnDelayMs;
        public Metadata(String mode, String filename, long size, int returnDelayMs) {
            if (!RAW.equals(mode) && !STOP_AND_WAIT.equals(mode) && !GBN.equals(mode) && !SR.equals(mode)) throw new IllegalArgumentException("Unsupported transfer mode");
            if (filename == null || filename.isBlank() || filename.equals(".") || filename.equals("..") || filename.contains("/") || filename.contains("\\") || filename.contains(":" ) || filename.indexOf('\0') >= 0)
                throw new IllegalArgumentException("Invalid base filename");
            if (filename.getBytes(StandardCharsets.UTF_8).length > 240 || size < 0 || chunks(size) >= 0xFFFFFFFEL || returnDelayMs < 0 || returnDelayMs > 60000)
                throw new IllegalArgumentException("Invalid file size, name or delay (0..60000 ms)");
            this.mode = mode; this.filename = filename; this.size = size; this.returnDelayMs = returnDelayMs;
        }
        public int chunkLength(long index) {
            if (index < 0 || index >= chunks(size)) return -1;
            return (int)Math.min(MSS, size - index * MSS);
        }
        public byte[] encode() throws IOException {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (DataOutputStream out = new DataOutputStream(bytes)) {
                out.writeByte(1); out.writeByte(RAW.equals(mode) ? 0 : STOP_AND_WAIT.equals(mode) ? 1 : GBN.equals(mode) ? 2 : 3);
                out.writeLong(size); out.writeInt(returnDelayMs); out.writeUTF(filename);
            }
            return bytes.toByteArray();
        }
        public static Metadata decode(byte[] bytes) throws IOException {
            try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes))) {
                int version = in.readUnsignedByte(), mode = in.readUnsignedByte();
                if (version != 1 || mode > 3) throw new IOException("Invalid metadata version/mode");
                long size = in.readLong(); int delay = in.readInt(); String name = in.readUTF();
                if (in.available() != 0) throw new IOException("Trailing metadata bytes");
                return new Metadata(mode == 0 ? RAW : mode == 1 ? STOP_AND_WAIT : mode == 2 ? GBN : SR, name, size, delay);
            }
        }
    }
    public static final class Report {
        public final long bytes;
        private final byte[] hash;
        public Report(long bytes, byte[] hash) {
            if (bytes < 0 || hash.length != 32) throw new IllegalArgumentException("Invalid report");
            this.bytes = bytes; this.hash = hash.clone();
        }
        public byte[] encode() throws IOException {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            try (DataOutputStream out = new DataOutputStream(b)) { out.writeLong(bytes); out.write(hash); }
            return b.toByteArray();
        }
        public static Report decode(byte[] b) throws IOException {
            if (b.length != 40) throw new IOException("Invalid report length");
            try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(b))) {
                long size = in.readLong(); byte[] hash = new byte[32]; in.readFully(hash); return new Report(size, hash);
            }
        }
        public boolean matches(Path file) throws IOException { return bytes == Files.size(file) && MessageDigest.isEqual(hash, sha256(file)); }
        public String hashHex() { StringBuilder b = new StringBuilder(); for (byte v : hash) b.append(String.format("%02x", v & 255)); return b.toString(); }
    }
    public static byte[] sha256(Path file) throws IOException {
        try {
            MessageDigest d = MessageDigest.getInstance("SHA-256");
            try (InputStream in = Files.newInputStream(file)) { byte[] b = new byte[8192]; int n; while ((n = in.read(b)) != -1) d.update(b, 0, n); }
            return d.digest();
        } catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
}
