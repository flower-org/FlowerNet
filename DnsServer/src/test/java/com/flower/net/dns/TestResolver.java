package com.flower.net.dns;

import io.netty.bootstrap.Bootstrap;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.InternetProtocolFamily;
import io.netty.channel.socket.nio.NioDatagramChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.handler.codec.dns.DatagramDnsQuery;
import io.netty.handler.codec.dns.DatagramDnsQueryDecoder;
import io.netty.handler.codec.dns.DatagramDnsResponse;
import io.netty.handler.codec.dns.DatagramDnsResponseEncoder;
import io.netty.handler.codec.dns.DefaultDnsQuestion;
import io.netty.handler.codec.dns.DefaultDnsRawRecord;
import io.netty.handler.codec.dns.DefaultDnsResponse;
import io.netty.handler.codec.dns.DnsQuery;
import io.netty.handler.codec.dns.DnsRecord;
import io.netty.handler.codec.dns.DnsRecordType;
import io.netty.handler.codec.dns.DnsResponse;
import io.netty.handler.codec.dns.DnsSection;
import io.netty.handler.codec.dns.TcpDnsQueryDecoder;
import io.netty.handler.codec.dns.TcpDnsResponseEncoder;
import io.netty.handler.ssl.SslContext;
import io.netty.handler.ssl.SslContextBuilder;
import io.netty.handler.ssl.util.SelfSignedCertificate;

import javax.annotation.Nullable;
import java.net.BindException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static com.flower.net.socksserver.FlowerSslContextBuilder.TLS_CIPHERS;
import static com.flower.net.socksserver.FlowerSslContextBuilder.TLS_PROTOCOLS;
import static io.netty.util.NetUtil.LOCALHOST4;

/**
 * A resolver on loopback for tests: answers every A query with {@link #address}. Listens on UDP and TCP on the same
 * port; the TCP side speaks TLS if a certificate is given, otherwise plain DNS.
 */
public final class TestResolver implements AutoCloseable {
    private final NioEventLoopGroup group = new NioEventLoopGroup(1);
    private final byte[] address;
    private final Channel udp;
    private final Channel spoofer;
    @Nullable private Channel tcp;
    private final int port;
    private final java.util.Set<Channel> connections = java.util.concurrent.ConcurrentHashMap.newKeySet();

    public final AtomicInteger udpQueries = new AtomicInteger();
    /** Queries received over TCP, or over TLS if this resolver has a certificate. */
    public final AtomicInteger streamQueries = new AtomicInteger();
    /** UDP answers have TC set and no records. */
    public volatile boolean truncateUdp;
    /** Queries are counted but not answered. */
    public volatile boolean silent;
    /** This many UDP queries, the first ones, are counted but not answered. */
    public volatile int udpQueriesToIgnore;
    /** UDP answers are sent this long after the query arrives. */
    public volatile long udpAnswerDelayMillis;
    /** TCP (or TLS) answers are sent this long after the query arrives. */
    public volatile long streamAnswerDelayMillis;
    /** TCP (or TLS) queries are counted but not answered; UDP still is. */
    public volatile boolean streamSilent;
    /** UDP answers are sent from another port, as someone guessing the query's ID would. */
    public volatile boolean answerUdpFromAnotherPort;

    /** Plain DNS over UDP and TCP, on 127.0.0.1. */
    public static TestResolver plain(int... address) throws Exception {
        return new TestResolver(LOCALHOST4, null, address);
    }

    /** Plain DNS over UDP and TCP, on {@code host} (127.0.0.1 or ::1). */
    public static TestResolver plainOn(InetAddress host, int... address) throws Exception {
        return new TestResolver(host, null, address);
    }

    /**
     * DNS over TLS with {@code certificate}, plus plain DNS over UDP on the same port, which nothing should use;
     * on 127.0.0.1.
     */
    public static TestResolver tls(SelfSignedCertificate certificate, int... address) throws Exception {
        return new TestResolver(LOCALHOST4, certificate, address);
    }

    /** As {@link #tls}, on {@code host} (127.0.0.1 or ::1). */
    public static TestResolver tlsOn(InetAddress host, SelfSignedCertificate certificate, int... address)
            throws Exception {
        return new TestResolver(host, certificate, address);
    }

    private TestResolver(InetAddress host, @Nullable SelfSignedCertificate certificate, int[] address)
            throws Exception {
        // Sockets of the host's own family, whatever the JVM prefers
        InternetProtocolFamily family = host instanceof Inet4Address
                ? InternetProtocolFamily.IPv4 : InternetProtocolFamily.IPv6;
        this.address = new byte[4];
        for (int i = 0; i < 4; i++) {
            this.address[i] = (byte) address[i];
        }
        SslContext sslCtx = certificate == null ? null
                : SslContextBuilder.forServer(certificate.certificate(), certificate.privateKey())
                        .protocols(TLS_PROTOCOLS).ciphers(TLS_CIPHERS).build();
        ServerBootstrap tcpBootstrap = new ServerBootstrap().group(group).channel(NioServerSocketChannel.class)
                .childHandler(new ChannelInitializer<SocketChannel>() {
                    @Override
                    protected void initChannel(SocketChannel ch) {
                        connections.add(ch);
                        if (sslCtx != null) {
                            ch.pipeline().addLast(sslCtx.newHandler(ch.alloc()));
                        }
                        ch.pipeline().addLast(new TcpDnsQueryDecoder())
                                .addLast(new TcpDnsResponseEncoder())
                                .addLast(new SimpleChannelInboundHandler<DnsQuery>() {
                                    @Override
                                    protected void channelRead0(ChannelHandlerContext ctx, DnsQuery query) {
                                        streamQueries.incrementAndGet();
                                        if (!silent && !streamSilent) {
                                            DnsResponse response =
                                                    answer(query, new DefaultDnsResponse(query.id()), false);
                                            ctx.executor().schedule(() -> ctx.writeAndFlush(response),
                                                    streamAnswerDelayMillis, TimeUnit.MILLISECONDS);
                                        }
                                    }
                                });
                    }
                });
        Bootstrap udpBootstrap = new Bootstrap().group(group).channelFactory(() -> new NioDatagramChannel(family))
                .handler(new ChannelInitializer<NioDatagramChannel>() {
                    @Override
                    protected void initChannel(NioDatagramChannel ch) {
                        ch.pipeline().addLast(new DatagramDnsQueryDecoder())
                                .addLast(new DatagramDnsResponseEncoder())
                                .addLast(new SimpleChannelInboundHandler<DatagramDnsQuery>() {
                                    @Override
                                    protected void channelRead0(ChannelHandlerContext ctx, DatagramDnsQuery query) {
                                        if (udpQueries.incrementAndGet() <= udpQueriesToIgnore || silent) {
                                            return;
                                        }
                                        DnsResponse response = answer(query,
                                                new DatagramDnsResponse(null, query.sender(), query.id()), truncateUdp);
                                        Channel from = answerUdpFromAnotherPort ? spoofer : ctx.channel();
                                        ctx.executor().schedule(() -> from.writeAndFlush(response),
                                                udpAnswerDelayMillis, TimeUnit.MILLISECONDS);
                                    }
                                });
                    }
                });
        try {
            InetAddress loopback = host;
            // The same port number for UDP and TCP; another process may hold the UDP one, so try again
            Channel tcpChannel = null;
            Channel udpChannel = null;
            for (int attempt = 0; udpChannel == null; attempt++) {
                tcpChannel = tcpBootstrap.bind(loopback, 0).sync().channel();
                try {
                    udpChannel = udpBootstrap.bind(loopback,
                            ((InetSocketAddress) tcpChannel.localAddress()).getPort()).sync().channel();
                } catch (Exception e) {
                    tcpChannel.close().sync();
                    if (!(e instanceof BindException) || attempt > 20) {
                        throw e;
                    }
                }
            }
            this.tcp = tcpChannel;
            this.udp = udpChannel;
            this.port = ((InetSocketAddress) udpChannel.localAddress()).getPort();
            this.spoofer = new Bootstrap().group(group).channelFactory(() -> new NioDatagramChannel(family))
                    .handler(new DatagramDnsResponseEncoder()).bind(loopback, 0).sync().channel();
        } catch (Throwable e) {
            group.shutdownGracefully(0, 0, TimeUnit.MILLISECONDS);
            throw e;
        }
    }

    private DnsResponse answer(DnsQuery query, DnsResponse response, boolean truncated) {
        DnsRecord question = query.recordAt(DnsSection.QUESTION, 0);
        response.setRecursionDesired(true).setRecursionAvailable(true).setTruncated(truncated);
        response.addRecord(DnsSection.QUESTION, new DefaultDnsQuestion(question.name(), question.type()));
        if (!truncated) {
            response.addRecord(DnsSection.ANSWER, new DefaultDnsRawRecord(question.name(), DnsRecordType.A, 60,
                    Unpooled.wrappedBuffer(address.clone())));
        }
        return response;
    }

    public int port() {
        return port;
    }

    /** The address this resolver listens on, UDP and TCP alike. */
    public InetAddress host() {
        return ((InetSocketAddress) udp.localAddress()).getAddress();
    }

    /** The address this resolver answers with. */
    public InetAddress answerAddress() throws Exception {
        return InetAddress.getByAddress(address);
    }

    /** Closes the TCP (or TLS) connections open now; new ones are still accepted. */
    public void closeConnections() throws InterruptedException {
        for (Channel connection : connections) {
            connection.close().sync();
        }
        connections.clear();
    }

    /** Stops accepting TCP (or TLS) connections; UDP keeps working. */
    public void closeStream() throws InterruptedException {
        Channel channel = tcp;
        tcp = null;
        if (channel != null) {
            channel.close().sync();
        }
    }

    @Override
    public void close() throws InterruptedException {
        if (group.isShuttingDown()) {
            return;
        }
        udp.close().sync();
        spoofer.close().sync();
        closeStream();
        group.shutdownGracefully(0, 0, TimeUnit.MILLISECONDS);
    }
}
