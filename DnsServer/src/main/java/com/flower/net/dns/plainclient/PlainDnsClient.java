package com.flower.net.dns.plainclient;

import com.flower.net.channelpool.AggressiveChannelPool;
import com.flower.net.channelpool.ChannelPool;
import com.flower.net.dns.dotclient.DecompressingDnsRecordDecoder;
import com.flower.net.dns.dotclient.TcpDnsQueryFullHeaderEncoder;
import com.flower.net.dns.dotclient.UpstreamDnsClient;
import com.flower.net.dns.dotclient.UpstreamQueryRegistry;
import io.netty.bootstrap.Bootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.FixedRecvByteBufAllocator;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.socket.DatagramChannel;
import io.netty.channel.socket.DatagramPacket;
import io.netty.channel.socket.InternetProtocolFamily;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioDatagramChannel;
import io.netty.channel.socket.nio.NioSocketChannel;
import io.netty.handler.codec.dns.DatagramDnsResponse;
import io.netty.handler.codec.dns.DatagramDnsResponseDecoder;
import io.netty.handler.codec.dns.DnsQuery;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;

/**
 * Resolves over regular, unencrypted DNS (RFC 1035): queries go over UDP, and a query whose answer comes back
 * truncated is asked again over TCP (RFC 7766). Never falls back to another server or transport.
 *
 * <p>All queries share one UDP socket, which isn't connected, so it keeps working when the machine's network
 * changes. A response is accepted only if it comes from the server's address and port and matches the ID and
 * question of a query in flight.
 */
public class PlainDnsClient extends UpstreamDnsClient {
    private static final Logger LOGGER = LoggerFactory.getLogger(PlainDnsClient.class);

    /** The largest UDP payload; replies are as large as the client's EDNS buffer size allows. */
    static final int MAX_UDP_MESSAGE_LENGTH = 65_535;

    private final InetSocketAddress dnsServer;
    private final Channel udpChannel;
    private final ChannelPool tcpPool;

    public PlainDnsClient(InetAddress dnsServerAddress, int dnsServerPort, boolean useCache)
            throws InterruptedException {
        this(dnsServerAddress, dnsServerPort, useCache, true);
    }

    /**
     * @param trackResolvedHosts whether to keep {@link #resolvedHosts()}; callers that never look IPs up
     *                           can turn it off to save its memory
     */
    public PlainDnsClient(InetAddress dnsServerAddress, int dnsServerPort, boolean useCache,
                          boolean trackResolvedHosts) throws InterruptedException {
        super(useCache, trackResolvedHosts);
        this.dnsServer = new InetSocketAddress(dnsServerAddress, dnsServerPort);
        try {
            InternetProtocolFamily family = dnsServerAddress instanceof Inet4Address
                    ? InternetProtocolFamily.IPv4 : InternetProtocolFamily.IPv6;
            Bootstrap udpBootstrap = new Bootstrap();
            udpBootstrap.group(group)
                    .channelFactory(() -> new NioDatagramChannel(family))
                    // The default buffer (2048 bytes) would cut larger replies short
                    .option(ChannelOption.RCVBUF_ALLOCATOR, new FixedRecvByteBufAllocator(MAX_UDP_MESSAGE_LENGTH))
                    .handler(new ChannelInitializer<DatagramChannel>() {
                        @Override
                        protected void initChannel(DatagramChannel ch) {
                            ch.pipeline()
                                    .addLast(new DatagramDnsResponseDecoder(new DecompressingDnsRecordDecoder()))
                                    .addLast(new UdpResponseHandler());
                        }
                    });
            // The wildcard of the socket's own family: bind(0) takes the JVM's preferred one, and the IPv6
            // wildcard can't be bound by an IPv4 socket (java.net.preferIPv6Addresses=true)
            // (literals: no lookup)
            String wildcard = family == InternetProtocolFamily.IPv4 ? "0.0.0.0" : "::";
            this.udpChannel = udpBootstrap.bind(new InetSocketAddress(wildcard, 0)).sync().channel();

            Bootstrap tcpBootstrap = new Bootstrap();
            tcpBootstrap.group(group)
                    .channel(NioSocketChannel.class)
                    .handler(new ChannelInitializer<SocketChannel>() {
                        @Override
                        protected void initChannel(SocketChannel ch) {
                            addDnsHandlers(ch.pipeline());
                        }
                    });
            // Connects on first use: nothing is opened unless an answer is truncated
            this.tcpPool = new AggressiveChannelPool(tcpBootstrap, dnsServerAddress, dnsServerPort,
                    MAX_PARALLEL_CHANNELS, null);
        } catch (Throwable e) {
            group.shutdownGracefully();
            throw e;
        }
    }

    @Override
    protected void sendAttempt(UpstreamQueryRegistry.PendingQuery pendingQuery, int attempt) {
        if (pendingQuery.usesStream(attempt)) {
            sendViaPool(tcpPool, pendingQuery, attempt);
        } else {
            sendUdp(pendingQuery, attempt);
        }
    }

    private void sendUdp(UpstreamQueryRegistry.PendingQuery pendingQuery, int attempt) {
        if (!pendingQuery.isCurrent(attempt)) {
            // Replaced by a TCP attempt meanwhile. If that happens just after this check, the datagram still goes
            // out: harmless, since a replaced attempt can't start another, and any answer to it is a valid answer
            return;
        }
        DnsQuery upstreamQuery = pendingQuery.retainUpstreamQuery();
        if (upstreamQuery == null) {
            // Already answered or abandoned
            return;
        }
        ByteBuf buf = udpChannel.alloc().ioBuffer(512);
        try {
            TcpDnsQueryFullHeaderEncoder.encodeMessage(upstreamQuery, buf);
        } catch (Exception e) {
            buf.release();
            LOGGER.warn("{} | Can't encode the query: {}", pendingQuery.originalId(), e.toString());
            retry(pendingQuery, attempt);
            return;
        } finally {
            upstreamQuery.release();
        }
        udpChannel.writeAndFlush(new DatagramPacket(buf, dnsServer)).addListener(writeFuture -> {
            if (!writeFuture.isSuccess()) {
                LOGGER.info("{} | Failed to send to {}: {}", pendingQuery.originalId(), dnsServer,
                        String.valueOf(writeFuture.cause()));
                retry(pendingQuery, attempt);
            }
        });
    }

    private final class UdpResponseHandler extends SimpleChannelInboundHandler<DatagramDnsResponse> {
        @Override
        protected void channelRead0(ChannelHandlerContext ctx, DatagramDnsResponse msg) {
            InetSocketAddress sender = msg.sender();
            if (sender == null || sender.getPort() != dnsServer.getPort()
                    || !dnsServer.getAddress().equals(sender.getAddress())) {
                LOGGER.info("Ignoring a DNS response from {}: expected {}", sender, dnsServer);
                return;
            }
            if (!msg.isTruncated()) {
                handleQueryResp(msg);
                return;
            }
            // The query stays pending, with its deadline: from now on it's asked over TCP. A truncated answer isn't
            // a failure, so the TCP query replaces the UDP attempt in progress, with a timer of its own, rather than
            // using up a retry. Later truncated answers (to earlier UDP attempts) change nothing
            UpstreamQueryRegistry.PendingQuery pendingQuery = pendingQueries().find(msg);
            if (pendingQuery != null) {
                switchToStream(pendingQuery);
            }
        }

        @Override
        public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
            // A malformed datagram says nothing about the others: the socket stays open
            LOGGER.info("Ignoring a malformed DNS response from {}: {}", dnsServer, cause.toString());
        }
    }

    /** The server this client resolves through. */
    public InetSocketAddress dnsServer() {
        return dnsServer;
    }
}
