package com.flower.net.packetui.server;

import com.google.common.base.Splitter;
import inet.ipaddr.AddressStringException;
import inet.ipaddr.AddressStringParameters.RangeParameters;
import inet.ipaddr.IPAddress;
import inet.ipaddr.IPAddressString;
import inet.ipaddr.IPAddressStringParameters;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/**
 * An immutable set of IPv4/IPv6 subnets in CIDR notation, e.g. {@code 10.42.0.0/24, 203.0.113.10, fd00::/8}.
 * An address without a prefix is a single host. Host bits after the prefix are ignored.
 * Only plain IP literals are accepted (no host names, wildcards, ranges or masks), so parsing and matching never
 * trigger a DNS lookup. Thread-safe.
 */
public final class Subnets {
    public static final Subnets EMPTY = new Subnets(List.of());

    private static final IPAddressStringParameters STRICT = new IPAddressStringParameters.Builder()
            .allowEmpty(false)
            .allowAll(false)
            .allowSingleSegment(false)
            .allowPrefixOnly(false)
            .allowMask(false)
            .setRangeOptions(RangeParameters.NO_RANGE)
            .getIPv4AddressParametersBuilder().allow_inet_aton(false).getParentBuilder()
            .toParams();

    private final List<IPAddress> subnets;
    /** The same subnets as network bytes (4 or 16, host bits zero) and prefix lengths, matched without allocating */
    private final byte[][] networks;
    private final int[] prefixLengths;

    private Subnets(List<IPAddress> subnets) {
        this.subnets = List.copyOf(subnets);
        networks = new byte[subnets.size()][];
        prefixLengths = new int[subnets.size()];
        for (int i = 0; i < subnets.size(); i++) {
            IPAddress subnet = subnets.get(i);
            networks[i] = subnet.getBytes();
            Integer prefixLength = subnet.getNetworkPrefixLength();
            prefixLengths[i] = prefixLength == null ? subnet.getBitCount() : prefixLength;
        }
    }

    /**
     * Parses subnets separated by commas and/or whitespace. Blank text gives {@link #EMPTY}.
     * @throws IllegalArgumentException naming the first invalid entry
     */
    public static Subnets parse(String text) {
        List<IPAddress> subnets = new ArrayList<>();
        for (String entry : Splitter.onPattern("[,\\s]+").omitEmptyStrings().split(text)) {
            try {
                // toPrefixBlock clears host bits: 10.42.0.1/24 -> 10.42.0.0/24
                subnets.add(new IPAddressString(entry, STRICT).toAddress().toPrefixBlock());
            } catch (AddressStringException e) {
                throw new IllegalArgumentException("Not an IP address or subnet: " + entry, e);
            }
        }
        return subnets.isEmpty() ? EMPTY : new Subnets(subnets);
    }

    /** Whether {@code ip} (an IP literal) is in any of the subnets. False for anything that isn't an IP literal. */
    public boolean contains(String ip) {
        if (subnets.isEmpty()) {
            return false;
        }
        IPAddress address = new IPAddressString(ip, STRICT).getAddress();
        if (address == null || address.isPrefixed()) {
            return false;
        }
        byte[] bytes = address.getBytes();
        return contains(bytes, 0, bytes.length);
    }

    /**
     * Whether the address in {@code buffer} at {@code offset} is in any of the subnets: {@code length} 4 for IPv4,
     * 16 for IPv6 (anything else matches nothing). An IPv4 address never matches an IPv6 subnet or vice versa, as in
     * {@link #contains(String)}. Reads the bytes in place, so it's cheap enough for every packet.
     */
    public boolean contains(byte[] buffer, int offset, int length) {
        for (int i = 0; i < networks.length; i++) {
            byte[] network = networks[i];
            if (network.length == length && inPrefix(network, prefixLengths[i], buffer, offset)) {
                return true;
            }
        }
        return false;
    }

    private static boolean inPrefix(byte[] network, int prefixLength, byte[] buffer, int offset) {
        int fullBytes = prefixLength >>> 3;
        for (int i = 0; i < fullBytes; i++) {
            if (network[i] != buffer[offset + i]) {
                return false;
            }
        }
        int remainingBits = prefixLength & 7;
        if (remainingBits == 0) {
            return true;
        }
        int mask = (0xFF << (8 - remainingBits)) & 0xFF;
        return ((network[fullBytes] ^ buffer[offset + fullBytes]) & mask) == 0;
    }

    public boolean isEmpty() {
        return subnets.isEmpty();
    }

    /** Normalized form, e.g. {@code 10.42.0.0/24, 203.0.113.10}; parses back to the same subnets. */
    @Override
    public String toString() {
        return subnets.stream().map(IPAddress::toCanonicalString).collect(Collectors.joining(", "));
    }
}
