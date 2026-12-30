package com.flower.net.packetui.bench;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.SocketChannel;
import java.nio.file.Path;
import java.util.BitSet;
import java.util.List;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;

/**
 * Plays nfbridge: sends packets to the decider over its Unix socket on a fixed schedule (open loop) and times each
 * answer from when the packet was due, not from when it could be sent. So when the decider falls behind, the wait
 * shows up in the latency instead of quietly slowing the load down. At most {@code window} requests are in flight,
 * as with nfbridge's queue; when it's full, sending waits.
 *
 * <p>Packets are headers-only IPv4 TCP, from 192.168.1.10 (inside the internal subnets) to the scenario's
 * destinations on port 443, at the LOCAL_OUT hook.
 */
final class LoadGenerator {
    static final int MAGIC = 0x4E464252;
    static final int DECISION_ALLOW = 1;
    static final int LOCAL_OUT = 3;
    /** Destinations are 100.64.0.0 + index: outside the internal subnets, so the destination is the server */
    static final int DESTINATION_BASE = (100 << 24) | (64 << 16);
    static final int DESTINATION_PORT = 443;

    private final Path socket;
    private final List<Scenario.Segment> segments;
    private final int pool;
    private final int window;
    private final int capacity;
    /** Added to every destination index, to keep warm-up traffic away from the measured destinations */
    private final int destinationOffset;

    /**
     * When each packet was due (nanoTime), replaced by its latency in nanos once answered. The generator's only
     * per-packet memory: its size is reported so heap figures can leave it out.
     */
    final long[] times;
    final BitSet destinationsSeen = new BitSet();
    /** Whether the as-fast-as-possible traffic hit {@link #MAX_RATE_CAPACITY} and stopped early */
    volatile boolean capacityReached;
    volatile int sent;
    volatile int answered;
    volatile int notAllowed;
    /** Answers per second the arrays are sized for when sending as fast as possible */
    static final long MAX_RATE_CAPACITY = 400_000;
    volatile long firstSendNanos;
    volatile long lastAnswerNanos;
    /** The last packet's destination index */
    volatile int lastDestination = -1;
    final AtomicReference<Throwable> failure = new AtomicReference<>();
    Thread writer;
    Thread reader;

    LoadGenerator(Path socket, List<Scenario.Segment> segments, int pool, int window, int destinationOffset) {
        this.socket = socket;
        this.destinationOffset = destinationOffset;
        this.segments = segments;
        this.pool = pool;
        this.window = window;
        long count = 0;
        boolean unbounded = false;
        for (Scenario.Segment segment : segments) {
            if (Double.isInfinite(segment.pps())) {
                unbounded = true;
            } else {
                count += Math.round(segment.pps() * segment.millis() / 1000.0);
            }
        }
        this.capacity = (int) Math.min(Integer.MAX_VALUE - 8,
                unbounded ? count + MAX_RATE_CAPACITY * maxMillis(segments) / 1000 : count);
        this.times = new long[capacity];
    }

    private static long maxMillis(List<Scenario.Segment> segments) {
        long millis = 0;
        for (Scenario.Segment segment : segments) {
            if (Double.isInfinite(segment.pps())) {
                millis += segment.millis();
            }
        }
        return millis;
    }

    long arrayBytes() {
        return 16L + 8L * times.length;
    }

    /** The destination index of packet {@code index}. */
    static int destinationOf(int index, int pool) {
        return pool == 0 ? index : (int) ((index * 2_654_435_761L) % pool);
    }

    /** IPv4 address of destination {@code index}, as text. */
    static String destinationHost(int index) {
        int ip = DESTINATION_BASE + index;
        return ((ip >>> 24) & 0xFF) + "." + ((ip >>> 16) & 0xFF) + "." + ((ip >>> 8) & 0xFF) + "." + (ip & 0xFF);
    }

    /** Connects and runs the traffic to the end; returns once every packet is answered. */
    void run() throws Exception {
        try (SocketChannel channel = SocketChannel.open(StandardProtocolFamily.UNIX)) {
            channel.connect(UnixDomainSocketAddress.of(socket));
            // Not Channels.newInputStream/newOutputStream: both hold the channel's blocking lock while they wait, so a
            // read waiting for an answer would block every write. The channel itself reads and writes independently.
            DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new OutputStream() {
                @Override
                public void write(int b) throws IOException {
                    write(new byte[] {(byte) b}, 0, 1);
                }

                @Override
                public void write(byte[] bytes, int offset, int length) throws IOException {
                    ByteBuffer buffer = ByteBuffer.wrap(bytes, offset, length);
                    while (buffer.hasRemaining()) {
                        channel.write(buffer);
                    }
                }
            }, 1 << 16));
            DataInputStream in = new DataInputStream(new BufferedInputStream(new InputStream() {
                @Override
                public int read() throws IOException {
                    byte[] one = new byte[1];
                    return read(one, 0, 1) < 0 ? -1 : one[0] & 0xFF;
                }

                @Override
                public int read(byte[] bytes, int offset, int length) throws IOException {
                    return length == 0 ? 0 : channel.read(ByteBuffer.wrap(bytes, offset, length));
                }
            }, 1 << 16));
            Semaphore inFlight = new Semaphore(window);
            int[] total = new int[] {-1};

            reader = new Thread(() -> {
                try {
                    read(in, inFlight, total);
                } catch (Throwable e) {
                    failure.compareAndSet(null, e);
                }
            }, "bench-reader");
            writer = new Thread(() -> {
                try {
                    write(out, inFlight, total);
                } catch (Throwable e) {
                    failure.compareAndSet(null, e);
                    reader.interrupt();
                }
            }, "bench-writer");
            reader.setDaemon(true);
            writer.setDaemon(true);
            reader.start();
            writer.start();
            writer.join();
            reader.join();
            if (failure.get() != null) {
                throw new IllegalStateException("load generator failed", failure.get());
            }
        }
    }

    private void write(DataOutputStream out, Semaphore inFlight, int[] total) throws Exception {
        byte[] packet = new byte[40];
        packet[0] = 0x45;
        packet[3] = 40;
        packet[8] = 64;
        packet[9] = 6; // TCP
        // 192.168.1.10
        packet[12] = (byte) 192;
        packet[13] = (byte) 168;
        packet[14] = 1;
        packet[15] = 10;
        packet[22] = (byte) (DESTINATION_PORT >>> 8);
        packet[23] = (byte) DESTINATION_PORT;
        packet[32] = 0x50; // TCP data offset

        long start = System.nanoTime();
        firstSendNanos = start;
        long segmentStart = start;
        int index = 0;
        for (Scenario.Segment segment : segments) {
            long segmentEnd = segmentStart + segment.millis() * 1_000_000L;
            if (segment.pps() == 0) {
                sleepUntil(segmentEnd, out);
            } else if (Double.isInfinite(segment.pps())) {
                while (System.nanoTime() < segmentEnd) {
                    if (index >= capacity) {
                        capacityReached = true;
                        break;
                    }
                    send(out, inFlight, packet, index, System.nanoTime());
                    index++;
                }
            } else {
                long count = Math.round(segment.pps() * segment.millis() / 1000.0);
                double interval = 1e9 / segment.pps();
                for (long k = 0; k < count && index < capacity; k++) {
                    long dueAt = segmentStart + (long) (k * interval);
                    if (System.nanoTime() < dueAt) {
                        sleepUntil(dueAt, out);
                    }
                    send(out, inFlight, packet, index, dueAt);
                    index++;
                }
            }
            // On schedule even when sending fell behind: packets due already go out at once, and their wait counts
            segmentStart = segmentEnd;
        }
        out.flush();
        synchronized (total) {
            total[0] = index;
            total.notifyAll();
        }
    }

    private void send(DataOutputStream out, Semaphore inFlight, byte[] packet, int index, long dueAt)
            throws IOException, InterruptedException {
        if (!inFlight.tryAcquire()) {
            out.flush();
            inFlight.acquire();
        }
        int dst = destinationOf(index, pool);
        destinationsSeen.set(dst);
        lastDestination = dst;
        int ip = DESTINATION_BASE + destinationOffset + dst;
        packet[16] = (byte) (ip >>> 24);
        packet[17] = (byte) (ip >>> 16);
        packet[18] = (byte) (ip >>> 8);
        packet[19] = (byte) ip;
        int srcPort = 32_768 + (index % 28_000);
        packet[20] = (byte) (srcPort >>> 8);
        packet[21] = (byte) srcPort;

        times[index] = dueAt;
        out.writeInt(MAGIC);
        out.writeShort(1);       // version
        out.writeShort(1);       // request
        out.writeLong(index);    // correlation
        out.writeInt(index);     // packet id
        out.writeShort(0x0800);  // IPv4
        out.writeByte(LOCAL_OUT);
        out.writeByte(0);        // flags
        out.writeInt(0);         // mark
        out.writeInt(0);         // indev
        out.writeInt(2);         // outdev
        out.writeInt(packet.length);
        out.write(packet);
        sent = index + 1;
    }

    private static void sleepUntil(long nanos, DataOutputStream out) throws IOException {
        out.flush();
        long left;
        while ((left = nanos - System.nanoTime()) > 0) {
            LockSupport.parkNanos(Math.min(left, 1_000_000L));
        }
    }

    private void read(DataInputStream in, Semaphore inFlight, int[] total) throws Exception {
        int index = 0;
        int rejected = 0;
        while (true) {
            synchronized (total) {
                if (total[0] >= 0 && index >= total[0]) {
                    break;
                }
            }
            if (index >= sent) {
                synchronized (total) {
                    if (total[0] >= 0 && index >= total[0]) {
                        break;
                    }
                }
                // Nothing in flight yet; wait for the writer without spinning a core
                LockSupport.parkNanos(50_000);
                continue;
            }
            if (in.readInt() != MAGIC || in.readUnsignedShort() != 1 || in.readUnsignedShort() != 2) {
                throw new IOException("bad response header at " + index);
            }
            long corr = in.readLong();
            int decision = in.readInt();
            long now = System.nanoTime();
            if (corr != index) {
                throw new IOException("response " + corr + " where " + index + " was expected");
            }
            // The writer stores the due time before it writes `sent`, and this answer means the request was out:
            // reading `sent` here makes the due time visible
            if (sent <= index) {
                throw new IOException("answer " + index + " before its request was sent");
            }
            times[index] = now - times[index];
            if (decision != DECISION_ALLOW) {
                rejected++;
                notAllowed = rejected;
            }
            lastAnswerNanos = now;
            index++;
            answered = index;
            inFlight.release();
        }
    }
}
