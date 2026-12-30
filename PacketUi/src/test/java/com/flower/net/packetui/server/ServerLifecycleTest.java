package com.flower.net.packetui.server;

import com.flower.net.dns.dotclient.ResolvedHosts;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.annotation.Nullable;
import java.net.BindException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class ServerLifecycleTest {
    static final int DNS_PORT = 5300;

    @TempDir Path dir;
    final ConnectionFilterDecider decider = new ConnectionFilterDecider();
    /** Released to let a fake DNS server finish closing */
    final CountDownLatch closeMayFinish = new CountDownLatch(1);
    final AtomicInteger dnsStarts = new AtomicInteger();
    final AtomicInteger dnsCloses = new AtomicInteger();
    final List<ServerLifecycle> lifecycles = new ArrayList<>();

    @AfterEach
    void stopAll() {
        closeMayFinish.countDown();
        for (ServerLifecycle lifecycle : lifecycles) {
            lifecycle.stopAndWait(10, TimeUnit.SECONDS);
        }
    }

    /** A DNS server whose close() blocks until closeMayFinish is released, like Netty's graceful shutdown */
    ServerLifecycle.Dns slowToCloseDns() {
        dnsStarts.incrementAndGet();
        return new ServerLifecycle.Dns() {
            @Override
            public @Nullable ResolvedHosts resolvedHosts() {
                return null;
            }

            @Override
            public void close() {
                try {
                    closeMayFinish.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                dnsCloses.incrementAndGet();
            }
        };
    }

    ServerLifecycle lifecycle(ServerLifecycle.DnsLauncher launcher) {
        ServerLifecycle lifecycle = new ServerLifecycle(decider, launcher, DNS_PORT);
        lifecycles.add(lifecycle);
        return lifecycle;
    }

    static ServerLifecycle.StartFailedException startFailure(CompletableFuture<?> future) {
        ExecutionException e = assertThrows(ExecutionException.class, () -> future.get(10, TimeUnit.SECONDS));
        return assertInstanceOf(ServerLifecycle.StartFailedException.class, e.getCause());
    }

    @Test
    public void startsAndStopsOffTheCallingThread() throws Exception {
        ServerLifecycle lifecycle = lifecycle((upstream, port) -> slowToCloseDns());
        Path socket = dir.resolve("nfbridge.sock");

        ServerLifecycle.Started started = lifecycle.start(socket.toString(), DnsUpstreamSettings.DEFAULT)
                .get(10, TimeUnit.SECONDS);
        assertEquals(new ServerLifecycle.Started(socket, DNS_PORT, null), started);
        assertTrue(lifecycle.isRunning());
        assertTrue(Files.exists(socket));

        // The DNS server takes as long as it likes to close; asking to stop returns at once regardless
        long before = System.nanoTime();
        CompletableFuture<Void> stopped = lifecycle.stop();
        assertTrue(System.nanoTime() - before < TimeUnit.SECONDS.toNanos(1));
        Thread.sleep(100);
        assertFalse(stopped.isDone());
        assertEquals(0, dnsCloses.get());

        closeMayFinish.countDown();
        stopped.get(10, TimeUnit.SECONDS);
        assertEquals(1, dnsCloses.get());
        assertFalse(lifecycle.isRunning());
        assertFalse(Files.exists(socket));
    }

    @Test
    public void operationsRunInTheOrderTheyWereAskedFor() throws Exception {
        closeMayFinish.countDown();
        ServerLifecycle lifecycle = lifecycle((upstream, port) -> slowToCloseDns());
        String socket = dir.resolve("nfbridge.sock").toString();

        // Asked for back to back without waiting, as a quick Start, Stop, Start would
        CompletableFuture<ServerLifecycle.Started> first = lifecycle.start(socket, DnsUpstreamSettings.DEFAULT);
        CompletableFuture<Void> stop = lifecycle.stop();
        CompletableFuture<ServerLifecycle.Started> second = lifecycle.start(socket, DnsUpstreamSettings.DEFAULT);

        first.get(10, TimeUnit.SECONDS);
        stop.get(10, TimeUnit.SECONDS);
        second.get(10, TimeUnit.SECONDS);
        assertEquals(2, dnsStarts.get());
        assertEquals(1, dnsCloses.get());
        assertTrue(lifecycle.isRunning());
    }

    @Test
    public void aSecondStartIsRefusedWhileRunning() throws Exception {
        ServerLifecycle lifecycle = lifecycle((upstream, port) -> slowToCloseDns());
        String socket = dir.resolve("nfbridge.sock").toString();
        lifecycle.start(socket, DnsUpstreamSettings.DEFAULT).get(10, TimeUnit.SECONDS);

        assertEquals("The server is already running.",
                startFailure(lifecycle.start(socket, DnsUpstreamSettings.DEFAULT)).getMessage());
        assertEquals(1, dnsStarts.get());
        assertTrue(lifecycle.isRunning());
    }

    @Test
    public void aDnsFailureLeavesNothingRunning() throws Exception {
        ServerLifecycle lifecycle = lifecycle((upstream, port) -> {
            throw new BindException("Address already in use");
        });
        Path socket = dir.resolve("nfbridge.sock");

        ServerLifecycle.StartFailedException failure = startFailure(
                lifecycle.start(socket.toString(), DnsUpstreamSettings.DEFAULT));
        assertEquals("Failed to start DNS server on port 5300:\njava.net.BindException: Address already in use",
                failure.getMessage());
        assertFalse(lifecycle.isRunning());
        assertFalse(Files.exists(socket));

        // Stopping afterwards is harmless
        lifecycle.stop().get(10, TimeUnit.SECONDS);
    }

    @Test
    public void invalidDnsSettingsStartNothing() throws Exception {
        ServerLifecycle lifecycle = lifecycle((upstream, port) -> slowToCloseDns());
        Path socket = dir.resolve("nfbridge.sock");
        DnsUpstreamSettings noAddress = new DnsUpstreamSettings(true, "", DnsUpstreamSettings.Protocol.PLAIN, "");

        ServerLifecycle.StartFailedException failure = startFailure(lifecycle.start(socket.toString(), noAddress));
        assertEquals("Invalid DNS settings:\nDNS server address is empty.", failure.getMessage());
        assertEquals(0, dnsStarts.get());
        assertFalse(lifecycle.isRunning());
        assertFalse(Files.exists(socket));
    }

    @Test
    public void anEmptySocketPathStartsNothing() {
        ServerLifecycle lifecycle = lifecycle((upstream, port) -> slowToCloseDns());

        ServerLifecycle.StartFailedException failure = startFailure(lifecycle.start("", DnsUpstreamSettings.DEFAULT));
        assertTrue(failure.getMessage().startsWith("Failed to start server on :\n"), failure.getMessage());
        assertEquals(0, dnsStarts.get());
        assertFalse(lifecycle.isRunning());
    }

    @Test
    public void stopAndWaitWaitsForTheDnsServerToClose() throws Exception {
        ServerLifecycle lifecycle = lifecycle((upstream, port) -> slowToCloseDns());
        lifecycle.start(dir.resolve("nfbridge.sock").toString(), DnsUpstreamSettings.DEFAULT).get(10, TimeUnit.SECONDS);

        assertFalse(lifecycle.stopAndWait(200, TimeUnit.MILLISECONDS));
        closeMayFinish.countDown();
        assertTrue(lifecycle.stopAndWait(10, TimeUnit.SECONDS));
        assertEquals(1, dnsCloses.get());
        assertFalse(lifecycle.isRunning());
    }

    @Test
    public void startFailuresArriveWrappedForWhenComplete() throws Exception {
        ServerLifecycle lifecycle = lifecycle((upstream, port) -> slowToCloseDns());
        CompletableFuture<Throwable> seen = new CompletableFuture<>();
        CompletableFuture<?> unused = lifecycle.start("", DnsUpstreamSettings.DEFAULT).whenComplete((started, error) -> {
            assertNull(started);
            seen.complete(error);
        });
        Throwable error = seen.get(10, TimeUnit.SECONDS);
        // ServerForm unwraps exactly this
        assertInstanceOf(CompletionException.class, error);
        assertInstanceOf(ServerLifecycle.StartFailedException.class, error.getCause());
    }
}
