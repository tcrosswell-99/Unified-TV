package io.unifiedtv.preview;

import org.junit.Test;
import static org.junit.Assert.*;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** Lanes: the shared background threads behave as each screen's own executor did (order, close, cancel), and io stays small. */
public class LanesTest {
    private static void await(CountDownLatch l) throws InterruptedException { assertTrue("timed out", l.await(10, TimeUnit.SECONDS)); }

    @Test public void serialLaneRunsOneAtATimeInOrder() throws Exception {
        Lanes.Lane lane = Lanes.serial("test-order");
        List<Integer> seen = Collections.synchronizedList(new ArrayList<>());
        AtomicInteger inside = new AtomicInteger(), most = new AtomicInteger();
        CountDownLatch done = new CountDownLatch(50);
        for (int i = 0; i < 50; i++) {
            int n = i;
            lane.execute(() -> {
                most.accumulateAndGet(inside.incrementAndGet(), Math::max);
                seen.add(n);
                Thread.yield();
                inside.decrementAndGet(); done.countDown();
            });
        }
        await(done);
        List<Integer> expected = new ArrayList<>(); for (int i = 0; i < 50; i++) expected.add(i);
        assertEquals("in the order given", expected, seen);
        assertEquals("never two at once", 1, most.get());
    }

    @Test public void jobRunsOnAThreadNamedAfterItsLane() throws Exception {
        Lanes.Lane lane = Lanes.serial("test-name");
        String[] name = new String[1]; boolean[] daemon = new boolean[1]; CountDownLatch done = new CountDownLatch(1);
        lane.execute(() -> { name[0] = Thread.currentThread().getName(); daemon[0] = Thread.currentThread().isDaemon(); done.countDown(); });
        await(done);
        assertEquals("test-name", name[0]);
        assertTrue(daemon[0]);
    }

    @Test public void closeDropsQueuedWorkAndInterruptsOnlyItsRunningJob() throws Exception {
        Lanes.Lane lane = Lanes.serial("test-close"), other = Lanes.serial("test-other");
        CountDownLatch started = new CountDownLatch(2), interrupted = new CountDownLatch(1), release = new CountDownLatch(1);
        AtomicBoolean queuedRan = new AtomicBoolean(), otherInterrupted = new AtomicBoolean();
        lane.execute(() -> {
            started.countDown();
            try { Thread.sleep(10_000); } catch (InterruptedException e) { interrupted.countDown(); }
        });
        Future<?> queued = lane.submit(() -> queuedRan.set(true));
        lane.execute(() -> queuedRan.set(true));
        CountDownLatch otherDone = new CountDownLatch(1);
        other.execute(() -> {
            started.countDown();
            try { release.await(); } catch (InterruptedException e) { otherInterrupted.set(true); }
            otherDone.countDown();
        });
        await(started);
        lane.close();
        await(interrupted);
        assertTrue("a queued submit is cancelled", queued.isCancelled());
        lane.execute(() -> queuedRan.set(true));   // after close: dropped, not thrown
        assertTrue("a submit after close is cancelled", lane.submit(() -> queuedRan.set(true)).isCancelled());
        release.countDown(); await(otherDone);
        Thread.sleep(50);
        assertFalse("queued and later jobs never run", queuedRan.get());
        assertFalse("another lane on the shared threads is not interrupted", otherInterrupted.get());
    }

    @Test public void aCloseInterruptNeverReachesTheNextLanesJob() throws Exception {
        // A lane closed as its job ends must not leave the shared thread interrupted for whatever runs there next.
        for (int round = 0; round < 50; round++) {
            Lanes.Lane lane = Lanes.serial("test-late");
            CountDownLatch ran = new CountDownLatch(1);
            lane.execute(ran::countDown);
            await(ran); lane.close();
            Lanes.Lane next = Lanes.serial("test-next");
            AtomicBoolean flagged = new AtomicBoolean(); CountDownLatch done = new CountDownLatch(1);
            next.execute(() -> { flagged.set(Thread.currentThread().isInterrupted()); done.countDown(); });
            await(done);
            assertFalse(flagged.get());
        }
    }

    @Test public void cancelInterruptsTheSubmittedJobAndTheLaneCarriesOn() throws Exception {
        Lanes.Lane lane = Lanes.serial("test-cancel");
        CountDownLatch started = new CountDownLatch(1), interrupted = new CountDownLatch(1), next = new CountDownLatch(1);
        AtomicBoolean nextSawInterrupt = new AtomicBoolean(true);
        Future<?> f = lane.submit(() -> { started.countDown(); try { Thread.sleep(10_000); } catch (InterruptedException e) { interrupted.countDown(); } });
        lane.execute(() -> { nextSawInterrupt.set(Thread.currentThread().isInterrupted()); next.countDown(); });
        await(started);
        assertTrue(f.cancel(true));
        await(interrupted); await(next);
        assertFalse("the next job starts uninterrupted", nextSawInterrupt.get());
    }

    @Test public void closeWhenDoneFinishesQueuedWorkButTakesNoMore() throws Exception {
        Lanes.Lane lane = Lanes.serial("test-drain");
        CountDownLatch gate = new CountDownLatch(1), done = new CountDownLatch(2);
        AtomicBoolean late = new AtomicBoolean();
        lane.execute(() -> { try { gate.await(); } catch (InterruptedException ignored) { } done.countDown(); });
        lane.execute(done::countDown);
        lane.closeWhenDone();
        lane.execute(() -> late.set(true));
        gate.countDown(); await(done);
        Thread.sleep(50);
        assertFalse(late.get());
        assertFalse(lane.busy());
    }

    @Test public void aFailingJobDoesNotStopTheLane() throws Exception {
        Lanes.Lane lane = Lanes.serial("test-failure");
        CountDownLatch after = new CountDownLatch(1);
        Thread.UncaughtExceptionHandler was = Thread.getDefaultUncaughtExceptionHandler();
        AtomicBoolean reported = new AtomicBoolean();
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> reported.set(e instanceof IllegalStateException));
        try {
            lane.execute(() -> { throw new IllegalStateException("job failed"); });
            lane.execute(after::countDown);
            await(after);
            for (int i = 0; i < 100 && !reported.get(); i++) Thread.sleep(10);
            assertTrue("the failure still reaches the thread's handler", reported.get());
        } finally { Thread.setDefaultUncaughtExceptionHandler(was); }
    }

    @Test public void wideLaneRunsUpToItsWidthAtOnce() throws Exception {
        Lanes.Lane lane = Lanes.lane("test-wide", 2);
        AtomicInteger inside = new AtomicInteger(), most = new AtomicInteger();
        CountDownLatch done = new CountDownLatch(8);
        for (int i = 0; i < 8; i++) lane.execute(() -> {
            most.accumulateAndGet(inside.incrementAndGet(), Math::max);
            try { Thread.sleep(30); } catch (InterruptedException ignored) { }
            inside.decrementAndGet(); done.countDown();
        });
        await(done);
        assertEquals(2, most.get());
    }

    @Test public void ioPoolIsSmallAndBackground() throws Exception {
        int jobs = Lanes.IO_THREADS * 3;
        AtomicInteger inside = new AtomicInteger(), most = new AtomicInteger();
        CountDownLatch all = new CountDownLatch(jobs);
        List<String> names = Collections.synchronizedList(new ArrayList<>());
        List<Integer> priorities = Collections.synchronizedList(new ArrayList<>());
        for (int i = 0; i < jobs; i++) Lanes.io().execute(() -> {
            most.accumulateAndGet(inside.incrementAndGet(), Math::max);
            names.add(Thread.currentThread().getName()); priorities.add(Thread.currentThread().getPriority());
            assertTrue(Thread.currentThread().isDaemon());
            try { Thread.sleep(40); } catch (InterruptedException ignored) { }
            inside.decrementAndGet(); all.countDown();
        });
        await(all);
        assertEquals("bounded at " + Lanes.IO_THREADS + " threads", Lanes.IO_THREADS, most.get());
        for (String n : names) assertTrue(n, n.startsWith("unified-io-"));
        for (int p : priorities) assertTrue("below normal priority", p < Thread.NORM_PRIORITY);
    }
}
