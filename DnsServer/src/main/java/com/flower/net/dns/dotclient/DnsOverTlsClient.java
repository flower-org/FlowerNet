package com.flower.net.dns.dotclient;

import com.flower.net.channelpool.AggressiveChannelPool;
import com.flower.net.channelpool.ChannelPool;
import com.flower.net.dns.dotclient.viasocks.AggressiveViaSocksChannelPool;
import com.flower.net.dns.dotclient.viasocks.Socks5Credentials;
import com.flower.net.utils.EmptyPipelineChannelInitializer;
import com.flower.net.utils.ServerUtil;
import io.netty.bootstrap.Bootstrap;

import io.netty.channel.Channel;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.ChannelPipeline;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioSocketChannel;

import io.netty.handler.ssl.SslContext;
import io.netty.handler.ssl.SslContextBuilder;
import io.netty.handler.ssl.SslHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.annotation.Nullable;
import javax.net.ssl.SSLException;
import javax.net.ssl.TrustManagerFactory;
import java.net.InetAddress;

import static com.flower.net.socksserver.FlowerSslContextBuilder.TLS_CIPHERS;
import static com.flower.net.socksserver.FlowerSslContextBuilder.TLS_PROTOCOLS;

/** Resolves over DNS over TLS (RFC 7858), directly or through a SOCKS5 proxy. Never falls back to anything else. */
public class DnsOverTlsClient extends UpstreamDnsClient {
    static final Logger LOGGER = LoggerFactory.getLogger(DnsOverTlsClient.class);

    static final Long SSL_HANDSHAKE_TIMEOUT_MILLIS = 1000L;

    private final InetAddress dnsServerAddress;
    private final int dnsServerPort;
    @Nullable protected final String bindClientToIp;

    private final ChannelPool channelPool;

    private final SslContext sslCtx;

    public DnsOverTlsClient(String socksServerHost, int socksServerPort,
                            String dnsServerHost, int dnsServerPort,
                            TrustManagerFactory trustManager, boolean useCache, @Nullable String bindClientToIp) throws SSLException {
        this(socksServerHost, socksServerPort, null, dnsServerHost, dnsServerPort, trustManager, useCache, bindClientToIp);
    }

    /** Connects to the DoT server through a SOCKS5 proxy, authenticating with {@code socksCredentials} if given. */
    public DnsOverTlsClient(String socksServerHost, int socksServerPort, @Nullable Socks5Credentials socksCredentials,
                            String dnsServerHost, int dnsServerPort,
                            TrustManagerFactory trustManager, boolean useCache, @Nullable String bindClientToIp) throws SSLException {
        // Everything that can fail runs before the superclass starts its threads
        this(newSslContext(trustManager), ServerUtil.getByName(socksServerHost), socksServerPort, socksCredentials,
                dnsServerHost, ServerUtil.getByName(dnsServerHost), dnsServerPort, useCache, true, bindClientToIp);
    }

    public DnsOverTlsClient(String dnsServerHost, int dnsServerPort, TrustManagerFactory trustManager, boolean useCache,
                            @Nullable String bindClientToIp) throws SSLException {
        this(dnsServerHost, dnsServerPort, trustManager, useCache, true, bindClientToIp);
    }

    /**
     * @param trackResolvedHosts whether to keep {@link #resolvedHosts()}; callers that never look IPs up
     *                           can turn it off to save its memory
     */
    public DnsOverTlsClient(String dnsServerHost, int dnsServerPort, TrustManagerFactory trustManager, boolean useCache,
                            boolean trackResolvedHosts, @Nullable String bindClientToIp) throws SSLException {
        this(newSslContext(trustManager), null, null, null,
                dnsServerHost, ServerUtil.getByName(dnsServerHost), dnsServerPort, useCache, trackResolvedHosts,
                bindClientToIp);
    }

    private DnsOverTlsClient(SslContext sslCtx,
                             @Nullable InetAddress socksServerAddress, @Nullable Integer socksServerPort,
                             @Nullable Socks5Credentials socksCredentials,
                             String dnsServerHost, InetAddress dnsServerAddress, int dnsServerPort,
                             boolean useCache, boolean trackResolvedHosts, @Nullable String bindClientToIp) {
        super(useCache, trackResolvedHosts);
        this.sslCtx = sslCtx;
        this.dnsServerAddress = dnsServerAddress;
        this.dnsServerPort = dnsServerPort;
        this.bindClientToIp = bindClientToIp;

        Bootstrap bootstrap = new Bootstrap();
        if (socksServerAddress != null && socksServerPort != null) {
            bootstrap.group(group)
                    .channel(NioSocketChannel.class)
                    .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, 10000)
                    .option(ChannelOption.SO_KEEPALIVE, true)
                    .handler(new EmptyPipelineChannelInitializer());

            this.channelPool = new AggressiveViaSocksChannelPool(bootstrap, socksServerAddress, socksServerPort,
                    socksCredentials,
                    dnsServerHost, dnsServerPort,
                    this,
                    MAX_PARALLEL_CHANNELS,
                    bindClientToIp);
        } else {
            bootstrap.group(group)
                .channel(NioSocketChannel.class)
                .handler(new ChannelInitializer<SocketChannel>() {
                    @Override
                    protected void initChannel(SocketChannel ch) {
                        ChannelPipeline p = ch.pipeline();
                        SslHandler sslHandler = newSslHandler(ch, SSL_HANDSHAKE_TIMEOUT_MILLIS);
                        p.addLast(sslHandler);
                        addDnsHandlers(p);
                    }
                });
            this.channelPool = new AggressiveChannelPool(bootstrap, dnsServerAddress, dnsServerPort,
                    MAX_PARALLEL_CHANNELS, bindClientToIp);
        }
    }

    private static SslContext newSslContext(TrustManagerFactory trustManager) throws SSLException {
        return SslContextBuilder
                .forClient()
                .protocols(TLS_PROTOCOLS)
                .ciphers(TLS_CIPHERS)
                .trustManager(trustManager)
                .build();
    }

    /** Creates a TLS handler for a connection to the DoT server, with a handshake timeout; failures are logged. */
    public SslHandler newSslHandler(Channel channel, long handshakeTimeoutMillis) {
        SslHandler sslHandler = sslCtx.newHandler(channel.alloc());
        sslHandler.setHandshakeTimeoutMillis(handshakeTimeoutMillis);
        sslHandler.handshakeFuture().addListener(future -> {
            if (!future.isSuccess()) {
                LOGGER.error("DnsOverTlsClient - TLS Handshake Failed", future.cause());
            }
        });
        return sslHandler;
    }

    @Override
    protected void sendAttempt(UpstreamQueryRegistry.PendingQuery pendingQuery, int attempt) {
        sendViaPool(channelPool, pendingQuery, attempt);
    }

    public SslContext getSslCtx() {
        return sslCtx;
    }

    /** The DoT server this client resolves through. */
    public InetAddress dnsServerAddress() {
        return dnsServerAddress;
    }

    public int dnsServerPort() {
        return dnsServerPort;
    }
}
