package packet;

public class Flags {
    public static final int SYN = 0x01;
    public static final int ACK = 0x02;
    public static final int FIN = 0x04;
    public static final int DATA = 0x08;

    private Flags() {
    }
}
