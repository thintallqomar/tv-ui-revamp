package tv.lounge.home;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A small client for the adb protocol, the one the TV's debugging service speaks on port 5555.
 * Lounge uses it on the TV itself (127.0.0.1) to start its input helper as the shell user.
 * Pure Java, so it is tested on a PC against the real TV.
 */
public final class AdbClient {

    public enum Result { OK, NEEDS_APPROVAL, FAILED }

    private static final int CNXN = 0x4e584e43, AUTH = 0x48545541, OPEN = 0x4e45504f,
            OKAY = 0x59414b4f, CLSE = 0x45534c43, WRTE = 0x45545257;
    private static final int VERSION = 0x01000001, MAX_DATA = 256 * 1024;
    private static final int AUTH_TOKEN = 1, AUTH_SIGNATURE = 2, AUTH_RSAPUBLICKEY = 3;
    /** ASN.1 DigestInfo prefix for SHA-1: adb signs its 20-byte token as if it were a SHA-1 digest. */
    private static final byte[] SHA1_PREFIX = {0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14};

    private final String host;
    private final int port;
    private final KeyPair key;
    private final String name;
    private Socket socket;
    private InputStream in;
    private OutputStream out;
    private int maxData = 4096;
    private volatile boolean closed;
    private final Map<Integer, Stream> streams = new ConcurrentHashMap<>();
    private final AtomicInteger nextId = new AtomicInteger(1);

    public AdbClient(String host, int port, KeyPair key) { this(host, port, key, "lounge@tv"); }

    public AdbClient(String host, int port, KeyPair key, String name) {
        this.host = host;
        this.port = port;
        this.key = key;
        this.name = name;
    }

    /**
     * Connects and signs in with the key. If the TV doesn't know the key yet, it offers it, which
     * shows the TV's "Allow USB debugging?" box, and waits up to approvalMs for the owner.
     * With offerKey false an unknown key never shows the box: it returns NEEDS_APPROVAL.
     * Once the key was offered, any failure (Cancel closes the connection) is NEEDS_APPROVAL.
     */
    public Result connect(int timeoutMs, int approvalMs, boolean offerKey) {
        boolean offered = false;
        try {
            socket = new Socket();
            socket.connect(new InetSocketAddress(host, port), timeoutMs);
            socket.setTcpNoDelay(true);
            socket.setSoTimeout(timeoutMs);
            in = socket.getInputStream();
            out = socket.getOutputStream();
            send(CNXN, VERSION, MAX_DATA, "host::\0".getBytes(StandardCharsets.UTF_8));
            boolean signed = false;
            while (true) {
                Message m;
                try {
                    m = read();
                } catch (SocketTimeoutException e) {
                    close();
                    return offered ? Result.NEEDS_APPROVAL : Result.FAILED;
                }
                if (m.command == CNXN) {
                    maxData = Math.max(1024, Math.min(m.arg1, MAX_DATA));
                    socket.setSoTimeout(0);
                    Thread t = new Thread(this::pump, "adb-reader");
                    t.setDaemon(true);
                    t.start();
                    return Result.OK;
                }
                if (m.command != AUTH || m.arg0 != AUTH_TOKEN) { close(); return Result.FAILED; }
                if (!signed) {
                    send(AUTH, AUTH_SIGNATURE, 0, sign(m.data));
                    signed = true;
                } else if (!offered && !offerKey) {
                    close();
                    return Result.NEEDS_APPROVAL;
                } else if (!offered) {
                    // The key isn't trusted yet: offer it. The TV asks the owner once.
                    send(AUTH, AUTH_RSAPUBLICKEY, 0, (publicKey((RSAPublicKey) key.getPublic(), name) + "\0").getBytes(StandardCharsets.UTF_8));
                    offered = true;
                    socket.setSoTimeout(Math.max(1, approvalMs));
                } else {
                    close();
                    return Result.NEEDS_APPROVAL;
                }
            }
        } catch (Exception e) {
            close();
            return offered ? Result.NEEDS_APPROVAL : Result.FAILED;
        }
    }

    public Result connect(int timeoutMs, int approvalMs) { return connect(timeoutMs, approvalMs, true); }

    public Result connect(int timeoutMs) { return connect(timeoutMs, timeoutMs, true); }

    /** Opens a service such as "exec:echo hi". Returns null if the TV refuses it. */
    public Stream open(String service) throws IOException {
        int local = nextId.getAndIncrement();
        Stream s = new Stream(local);
        streams.put(local, s);
        send(OPEN, local, 0, (service + "\0").getBytes(StandardCharsets.UTF_8));
        try {
            if (!s.opened.tryAcquire(10, TimeUnit.SECONDS) || s.remote == 0) { streams.remove(local); return null; }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
        return s;
    }

    public boolean isOpen() { return !closed && socket != null; }

    public void close() {
        closed = true;
        try { if (socket != null) socket.close(); } catch (IOException ignored) { }
        for (Stream s : streams.values()) s.ended();
        streams.clear();
    }

    /** One stream: bytes the service writes come out of read(); write() sends to its input. */
    public final class Stream {
        final int local;
        volatile int remote;
        final Semaphore opened = new Semaphore(0);
        final Semaphore canWrite = new Semaphore(0);
        final LinkedBlockingQueue<byte[]> data = new LinkedBlockingQueue<>();
        private final byte[] endMark = new byte[0];
        volatile boolean ended;

        Stream(int local) { this.local = local; }

        /** Sends bytes, in pieces the TV accepts, waiting for its OKAY after each. */
        public void write(byte[] b) throws IOException { write(b, 10_000); }

        /** As write(b), giving up (IOException) when the TV hasn't taken a piece within ms. */
        public synchronized void write(byte[] b, int ms) throws IOException {
            for (int off = 0; off < b.length; off += maxData) {
                if (ended) throw new IOException("stream closed");
                int n = Math.min(maxData, b.length - off);
                byte[] part = new byte[n];
                System.arraycopy(b, off, part, 0, n);
                send(WRTE, local, remote, part);
                try {
                    if (!canWrite.tryAcquire(ms, TimeUnit.MILLISECONDS)) throw new IOException("no answer");
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("interrupted");
                }
                if (ended) throw new IOException("stream closed");
            }
        }

        /** The next bytes, or null once the stream has ended or after ms with nothing. */
        public byte[] read(int ms) throws InterruptedException {
            byte[] d = data.poll(ms, TimeUnit.MILLISECONDS);
            if (d == endMark) { data.offer(endMark); return null; }
            return d;
        }

        public boolean isEnded() { return ended && (data.isEmpty() || data.peek() == endMark); }

        public void close() {
            if (!ended && remote != 0) {
                try { send(CLSE, local, remote, new byte[0]); } catch (IOException ignored) { }
            }
            ended();
            streams.remove(local);
        }

        void ended() {
            if (!ended) {
                ended = true;
                data.offer(endMark);
            }
            opened.release();
            canWrite.release();
        }
    }

    // ------------------------------------------------------------------ wire

    private void pump() {
        try {
            while (!closed) {
                Message m = read();
                Stream s = streams.get(m.arg1);
                if (s == null) continue;
                switch (m.command) {
                    case OKAY:
                        if (s.remote == 0) { s.remote = m.arg0; s.opened.release(); }
                        else s.canWrite.release();
                        break;
                    case WRTE:
                        s.data.offer(m.data);
                        send(OKAY, s.local, m.arg0, new byte[0]);
                        break;
                    case CLSE:
                        s.ended();
                        streams.remove(s.local);
                        break;
                    default:
                        break;
                }
            }
        } catch (IOException e) {
            // the connection went: every stream ends
        } finally {
            close();
        }
    }

    private static final class Message {
        int command, arg0, arg1;
        byte[] data;
    }

    private Message read() throws IOException {
        DataInputStream d = new DataInputStream(in);
        byte[] h = new byte[24];
        d.readFully(h);
        ByteBuffer b = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN);
        Message m = new Message();
        m.command = b.getInt();
        m.arg0 = b.getInt();
        m.arg1 = b.getInt();
        int len = b.getInt();
        if (len < 0 || len > MAX_DATA) throw new IOException("bad length " + len);
        m.data = new byte[len];
        d.readFully(m.data);
        return m;
    }

    private void send(int command, int arg0, int arg1, byte[] data) throws IOException {
        int sum = 0;
        for (byte x : data) sum += x & 0xff;
        ByteBuffer b = ByteBuffer.allocate(24 + data.length).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(command).putInt(arg0).putInt(arg1).putInt(data.length).putInt(sum).putInt(~command).put(data);
        synchronized (this) {
            if (out == null) throw new IOException("not connected");
            out.write(b.array());
            out.flush();
        }
    }

    private byte[] sign(byte[] token) throws Exception {
        Signature s = Signature.getInstance("NONEwithRSA");
        s.initSign(key.getPrivate());
        s.update(SHA1_PREFIX);
        s.update(token);
        return s.sign();
    }

    // ------------------------------------------------------------------ key format

    /**
     * adb's public key format: a little-endian struct of the modulus size in words, -1/n mod 2^32,
     * the modulus, R^2 mod n (R = 2^bits) and the exponent, in base64, then a space and a name.
     */
    public static String publicKey(RSAPublicKey k, String name) {
        BigInteger n = k.getModulus();
        int words = (n.bitLength() + 31) / 32;
        BigInteger r32 = BigInteger.ONE.shiftLeft(32);
        long n0inv = n.mod(r32).modInverse(r32).negate().mod(r32).longValue();
        BigInteger rr = BigInteger.ONE.shiftLeft(words * 32 * 2).mod(n);
        ByteBuffer b = ByteBuffer.allocate(4 + 4 + words * 4 * 2 + 4).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(words).putInt((int) n0inv);
        putWords(b, n, words);
        putWords(b, rr, words);
        b.putInt(k.getPublicExponent().intValue());
        return Base64.getEncoder().encodeToString(b.array()) + " " + name;
    }

    private static void putWords(ByteBuffer b, BigInteger v, int words) {
        BigInteger mask = BigInteger.ONE.shiftLeft(32).subtract(BigInteger.ONE);
        for (int i = 0; i < words; i++) b.putInt(v.shiftRight(32 * i).and(mask).intValue());
    }
}
