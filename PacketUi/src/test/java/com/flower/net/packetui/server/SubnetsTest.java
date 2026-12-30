package com.flower.net.packetui.server;

import inet.ipaddr.IPAddress;
import inet.ipaddr.IPAddressString;
import inet.ipaddr.ipv4.IPv4Address;
import inet.ipaddr.ipv6.IPv6Address;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class SubnetsTest {
    @Test
    public void blankIsEmpty() {
        assertSame(Subnets.EMPTY, Subnets.parse(""));
        assertSame(Subnets.EMPTY, Subnets.parse(" ,  , "));
        assertFalse(Subnets.EMPTY.contains("10.0.0.1"));
        assertEquals("", Subnets.EMPTY.toString());
    }

    @Test
    public void ipv4SubnetsAndHosts() {
        Subnets subnets = Subnets.parse("10.42.0.0/24, 203.0.113.10  172.16.0.0/12");
        assertTrue(subnets.contains("10.42.0.1"));
        assertTrue(subnets.contains("10.42.0.255"));
        assertFalse(subnets.contains("10.42.1.0"));
        assertTrue(subnets.contains("203.0.113.10"));
        assertFalse(subnets.contains("203.0.113.11"));
        assertTrue(subnets.contains("172.31.255.255"));
        assertFalse(subnets.contains("172.32.0.0"));
        assertFalse(subnets.contains("::1"));
    }

    @Test
    public void ipv6() {
        Subnets subnets = Subnets.parse("fd00::/8,::1");
        assertTrue(subnets.contains("fd12:3456::1"));
        assertFalse(subnets.contains("fe80::1"));
        assertTrue(subnets.contains("::1"));
        assertFalse(subnets.contains("127.0.0.1"));
    }

    @Test
    public void zeroPrefixMatchesWholeFamily() {
        Subnets subnets = Subnets.parse("0.0.0.0/0");
        assertTrue(subnets.contains("1.2.3.4"));
        assertFalse(subnets.contains("2001:db8::1"));
    }

    @Test
    public void hostBitsAreClearedAndToStringRoundTrips() {
        Subnets subnets = Subnets.parse("10.42.0.1/24 192.168.1.130/25 2001:DB8::1/32 8.8.8.8");
        assertEquals("10.42.0.0/24, 192.168.1.128/25, 2001:db8::/32, 8.8.8.8", subnets.toString());
        assertEquals(subnets.toString(), Subnets.parse(subnets.toString()).toString());
        assertTrue(subnets.contains("192.168.1.255"));
        assertFalse(subnets.contains("192.168.1.127"));
    }

    @Test
    public void nonLiteralsDontMatch() {
        Subnets subnets = Subnets.parse("0.0.0.0/0");
        assertFalse(subnets.contains("example.com"));
        assertFalse(subnets.contains(""));
    }

    @Test
    public void invalidEntriesThrow() {
        assertEquals("Not an IP address or subnet: example.com",
                assertThrows(IllegalArgumentException.class, () -> Subnets.parse("10.0.0.0/8, example.com")).getMessage());
        assertThrows(IllegalArgumentException.class, () -> Subnets.parse("10.0.0.0/33"));
        assertThrows(IllegalArgumentException.class, () -> Subnets.parse("10.0.0.0/-1"));
        assertThrows(IllegalArgumentException.class, () -> Subnets.parse("10.0.0.0/"));
        assertThrows(IllegalArgumentException.class, () -> Subnets.parse("10.0.0.0/x"));
        assertThrows(IllegalArgumentException.class, () -> Subnets.parse("::/129"));
        assertThrows(IllegalArgumentException.class, () -> Subnets.parse("10.0.0"));
        assertThrows(IllegalArgumentException.class, () -> Subnets.parse("10.0.0.*"));
        assertThrows(IllegalArgumentException.class, () -> Subnets.parse("10.0.0.1-5"));
        assertThrows(IllegalArgumentException.class, () -> Subnets.parse("10.0.0.0/255.255.255.0"));
        assertThrows(IllegalArgumentException.class, () -> Subnets.parse("/24"));
    }

    @Test
    public void bytesInPlaceMatchLikeText() {
        Subnets subnets = Subnets.parse("10.42.0.0/24, 192.168.1.128/25, 203.0.113.10, fd00::/8, 2001:db8::/33, ::1");
        byte[] packet = new byte[40];
        // An IPv4 address at offset 12, as in an IPv4 header
        System.arraycopy(new byte[]{10, 42, 0, (byte) 200}, 0, packet, 12, 4);
        assertTrue(subnets.contains(packet, 12, 4));
        System.arraycopy(new byte[]{(byte) 192, (byte) 168, 1, 127}, 0, packet, 12, 4);
        assertFalse(subnets.contains(packet, 12, 4));
        // 2001:db8:7fff:: is in 2001:db8::/33, 2001:db8:8000:: isn't: the prefix ends inside a byte
        byte[] inside = new IPAddressString("2001:db8:7fff::1").getAddress().getBytes();
        System.arraycopy(inside, 0, packet, 24, 16);
        assertTrue(subnets.contains(packet, 24, 16));
        packet[24 + 4] = (byte) 0x80;
        assertFalse(subnets.contains(packet, 24, 16));
        // Lengths other than 4 and 16 match nothing
        assertFalse(Subnets.parse("0.0.0.0/0").contains(packet, 0, 5));
        assertFalse(Subnets.EMPTY.contains(packet, 12, 4));
    }

    /** Random subnets and addresses near them: matching bytes agrees with the IPAddress library's contains. */
    @Test
    public void bytesAgreeWithTheLibrary() {
        Random random = new Random(42);
        for (int round = 0; round < 300; round++) {
            List<String> entries = new ArrayList<>();
            List<IPAddress> blocks = new ArrayList<>();
            for (int i = 0, n = 1 + random.nextInt(4); i < n; i++) {
                boolean v4 = random.nextBoolean();
                byte[] bytes = new byte[v4 ? 4 : 16];
                random.nextBytes(bytes);
                int bits = bytes.length * 8;
                IPAddress address = v4 ? new IPv4Address(bytes) : new IPv6Address(bytes);
                String entry = random.nextInt(5) == 0 ? address.toCanonicalString()
                        : address.toCanonicalString() + "/" + random.nextInt(bits + 1);
                entries.add(entry);
                blocks.add(new IPAddressString(entry).getAddress().toPrefixBlock());
            }
            Subnets subnets = Subnets.parse(String.join(", ", entries));
            for (int probe = 0; probe < 50; probe++) {
                IPAddress near = blocks.get(random.nextInt(blocks.size()));
                byte[] bytes = near.getBytes();
                // Flip one random bit: sometimes inside the prefix, sometimes after it
                int bit = random.nextInt(bytes.length * 8);
                bytes[bit / 8] ^= (byte) (0x80 >>> (bit % 8));
                IPAddress address = bytes.length == 4 ? new IPv4Address(bytes) : new IPv6Address(bytes);
                boolean expected = blocks.stream().anyMatch(block -> block.contains(address));
                byte[] packet = new byte[bytes.length + 7];
                System.arraycopy(bytes, 0, packet, 7, bytes.length);
                assertEquals(expected, subnets.contains(packet, 7, bytes.length), entries + " " + address);
                assertEquals(expected, subnets.contains(address.toCanonicalString()), entries + " " + address);
            }
        }
    }
}
