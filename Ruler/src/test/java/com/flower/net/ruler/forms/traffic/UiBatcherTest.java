package com.flower.net.ruler.forms.traffic;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UiBatcherTest {
    @Test
    void oneQueuedTaskCarriesAllPendingItemsInOrder() {
        List<Runnable> tasks = new ArrayList<>();
        List<List<Integer>> batches = new ArrayList<>();
        UiBatcher<Integer> batcher = new UiBatcher<>(tasks::add, batches::add);

        for (int i = 0; i < 1000; i++) {
            batcher.add(i);
        }
        assertEquals(1, tasks.size());

        tasks.remove(0).run();
        assertEquals(1, batches.size());
        assertEquals(1000, batches.get(0).size());
        for (int i = 0; i < 1000; i++) {
            assertEquals(i, batches.get(0).get(i));
        }
        assertTrue(tasks.isEmpty());

        batcher.add(1000);
        assertEquals(1, tasks.size());
    }

    @Test
    void itemsAddedWhileDrainingGetAnotherTask() {
        List<Runnable> tasks = new ArrayList<>();
        List<List<Integer>> batches = new ArrayList<>();
        AtomicReference<UiBatcher<Integer>> holder = new AtomicReference<>();
        holder.set(new UiBatcher<>(tasks::add, batch -> {
            batches.add(batch);
            if (batch.get(0) == 0) {
                holder.get().add(1);
            }
        }));
        holder.get().add(0);
        tasks.remove(0).run();
        assertEquals(1, tasks.size());
        tasks.remove(0).run();
        assertEquals(List.of(List.of(0), List.of(1)), batches);
    }

    @Test
    void oversizedBacklogIsSplitAcrossTasks() {
        List<Runnable> tasks = new ArrayList<>();
        List<List<Integer>> batches = new ArrayList<>();
        UiBatcher<Integer> batcher = new UiBatcher<>(tasks::add, batches::add);
        int total = UiBatcher.MAX_BATCH * 2 + 5;
        for (int i = 0; i < total; i++) {
            batcher.add(i);
        }
        while (!tasks.isEmpty()) {
            tasks.remove(0).run();
        }
        assertEquals(List.of(UiBatcher.MAX_BATCH, UiBatcher.MAX_BATCH, 5), batches.stream().map(List::size).toList());
    }

    /** Several producer threads and a single consumer thread: each item arrives exactly once, each producer's in order */
    @Test
    void concurrentProducersLoseNothing() throws InterruptedException {
        ConcurrentLinkedQueue<Runnable> tasks = new ConcurrentLinkedQueue<>();
        List<long[]> received = new ArrayList<>();
        UiBatcher<long[]> batcher = new UiBatcher<>(tasks::add, received::addAll);
        int producers = 4;
        int perProducer = 200_000;
        CountDownLatch done = new CountDownLatch(producers);
        AtomicBoolean stop = new AtomicBoolean();
        Thread ui = new Thread(() -> {
            while (!stop.get() || !tasks.isEmpty()) {
                Runnable task = tasks.poll();
                if (task != null) {
                    task.run();
                } else {
                    Thread.onSpinWait();
                }
            }
        });
        ui.start();
        for (int p = 0; p < producers; p++) {
            long producer = p;
            new Thread(() -> {
                for (int i = 0; i < perProducer; i++) {
                    batcher.add(new long[] { producer, i });
                }
                done.countDown();
            }).start();
        }
        assertTrue(done.await(60, TimeUnit.SECONDS));
        stop.set(true);
        ui.join(60_000);

        assertEquals((long) producers * perProducer, received.size());
        long[] next = new long[producers];
        for (long[] item : received) {
            assertEquals(next[(int) item[0]]++, item[1]);
        }
    }
}
