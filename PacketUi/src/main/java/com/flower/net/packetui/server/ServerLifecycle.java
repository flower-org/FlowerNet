package com.flower.net.packetui.server;

import com.flower.net.dns.DnsServer;
import com.flower.net.dns.dotclient.ResolvedHosts;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.annotation.Nullable;
import java.io.IOException;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Starts and stops the decider server and the DNS server away from the JavaFX thread: both can block for seconds
 * (stopping waits for the accept thread and for Netty's graceful shutdown). Operations run one at a time, in the order
 * they were asked for, on one background thread; the returned futures complete on it.
 */
public final class ServerLifecycle {
    private static final Logger LOGGER = LoggerFactory.getLogger(ServerLifecycle.class);

    /** A running DNS server, as far as the lifecycle is concerned. */
    public interface Dns {
        /** The hosts it resolved, looked up by IP; null if it doesn't track them. */
        @Nullable ResolvedHosts resolvedHosts();

        /** Stops it; may block. */
        void close();
    }

    /** Starts the DNS server; either returns a running one, or leaves nothing running. */
    public interface DnsLauncher {
        Dns start(@Nullable DnsUpstreamSettings.Upstream upstream, int port) throws Exception;
    }

    /** The production DNS server, caching answers. */
    public static final DnsLauncher DNS_SERVER = (upstream, port) -> {
        DnsServer server = DnsUpstreamSettings.start(upstream, port, true);
        return new Dns() {
            @Override
            public @Nullable ResolvedHosts resolvedHosts() {
                return server.resolvedHosts();
            }

            @Override
            public void close() {
                server.close();
            }
        };
    };

    /** What a successful start runs. */
    public record Started(Path socketPath, int dnsPort, @Nullable DnsUpstreamSettings.Upstream dnsUpstream) {}

    /** A start that failed and left nothing running; the message is for the user. */
    public static final class StartFailedException extends Exception {
        StartFailedException(String message, @Nullable Throwable cause) {
            super(message, cause);
        }
    }

    private final ConnectionFilterDecider decider;
    private final DeciderServer server;
    private final DnsLauncher dnsLauncher;
    private final int dnsPort;
    private final ExecutorService executor;
    /** Background thread only */
    @Nullable private Dns dns;

    public ServerLifecycle(ConnectionFilterDecider decider, DnsLauncher dnsLauncher, int dnsPort) {
        this.decider = decider;
        this.server = new DeciderServer(decider);
        this.dnsLauncher = dnsLauncher;
        this.dnsPort = dnsPort;
        executor = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "server-lifecycle");
            thread.setDaemon(true);
            return thread;
        });
    }

    /**
     * Checks the DNS settings, then starts the decider server on {@code socketPathText} and the DNS server.
     * Completes with {@link Started}, or exceptionally with a {@link StartFailedException} (wrapped in a
     * {@link CompletionException}) once nothing is left running.
     * @param socketPathText the socket path as typed (trimmed)
     * @param dnsSettings the DNS settings as entered; checked here, as reading a certificate touches the disk
     */
    public CompletableFuture<Started> start(String socketPathText, DnsUpstreamSettings dnsSettings) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                return doStart(socketPathText, dnsSettings);
            } catch (StartFailedException e) {
                throw new CompletionException(e);
            }
        }, executor);
    }

    Started doStart(String socketPathText, DnsUpstreamSettings dnsSettings) throws StartFailedException {
        if (server.isRunning()) {
            throw new StartFailedException("The server is already running.", null);
        }
        // Checked before anything starts, so a mistake here leaves nothing half running
        DnsUpstreamSettings.Upstream dnsUpstream;
        try {
            dnsUpstream = dnsSettings.validate();
        } catch (IllegalArgumentException e) {
            throw new StartFailedException("Invalid DNS settings:\n" + e.getMessage(), e);
        }
        Path socketPath;
        try {
            if (socketPathText.isEmpty()) {
                throw new InvalidPathException(socketPathText, "Socket path is empty");
            }
            socketPath = Path.of(socketPathText);
            server.start(socketPath);
        } catch (IOException | InvalidPathException | UnsupportedOperationException e) {
            throw new StartFailedException("Failed to start server on " + socketPathText + ":\n" + e, e);
        }
        try {
            Dns newDns = dnsLauncher.start(dnsUpstream, dnsPort);
            dns = newDns;
            decider.setResolvedHosts(newDns.resolvedHosts());
        } catch (Exception e) {
            server.stop();
            throw new StartFailedException("Failed to start DNS server on port " + dnsPort
                    + (dnsUpstream == null ? "" : " with upstream " + dnsUpstream) + ":\n" + e, e);
        }
        return new Started(socketPath, dnsPort, dnsUpstream);
    }

    /** Stops whatever is running, after any operation asked for earlier. Never completes exceptionally. */
    public CompletableFuture<Void> stop() {
        return CompletableFuture.runAsync(this::doStop, executor);
    }

    void doStop() {
        server.stop();
        decider.setResolvedHosts(null);
        Dns currentDns = dns;
        dns = null;
        if (currentDns != null) {
            try {
                currentDns.close();
            } catch (RuntimeException e) {
                LOGGER.warn("Failed to stop the DNS server", e);
            }
        }
    }

    /**
     * For exit: stops whatever is running and waits for it, at most {@code timeout}.
     * @return false if it didn't finish in time
     */
    public boolean stopAndWait(long timeout, TimeUnit unit) {
        try {
            stop().get(timeout, unit);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (ExecutionException | TimeoutException e) {
            LOGGER.warn("Servers didn't stop cleanly", e);
            return false;
        }
    }

    /** Whether the decider server is running right now; for tests. */
    boolean isRunning() {
        return server.isRunning();
    }
}
