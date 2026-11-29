package io.unifiedtv.preview;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The app's background work, on threads that are shared and reused instead of one new thread per screen or per job.
 *
 * <ul>
 * <li>{@link #io()}: one small pool ({@link #IO_THREADS} daemon threads at Android's background priority, named
 * "unified-io-N") for short jobs that need no order and are never cancelled: a button's Home Assistant call, a cache
 * cleared, a list fetched once. Its threads go away after a short idle spell.</li>
 * <li>{@link #serial(String)}: an ordered lane for one screen, in place of that screen's own single-thread executor. Jobs
 * run one at a time, in the order given, on a reused thread named after the lane while it runs. {@link Lane#close()}
 * (the screen's onDestroy) drops what is queued and interrupts only the lane's own running job, as
 * {@code shutdownNow()} did; nothing else sharing the threads is touched. {@link #lane(String, int)} is the same with
 * up to {@code width} jobs at once (a screen that loaded two posters at a time keeps doing so).</li>
 * </ul>
 *
 * Lanes run on a pool that grows with demand, so one screen's slow network call never waits behind another's: the timing
 * each screen had with its own thread is kept. Nothing here holds an Activity: a lane is a field of its screen, and a
 * job only references what it captured while it runs. A job's uncaught exception still reaches the thread's handler,
 * as it did on the screen's own executor, and the lane carries on with the next job.
 */
final class Lanes {
    private Lanes() {}

    static final int IO_THREADS = 3;
    private static final long IDLE_SECONDS = 30;

    private static final ThreadPoolExecutor IO = new ThreadPoolExecutor(IO_THREADS, IO_THREADS, IDLE_SECONDS, TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(), threads("unified-io", Thread.NORM_PRIORITY - 1));
    private static final ThreadPoolExecutor LANES = new ThreadPoolExecutor(0, Integer.MAX_VALUE, IDLE_SECONDS, TimeUnit.SECONDS,
            new SynchronousQueue<>(), threads("unified-lane", Thread.NORM_PRIORITY));
    static { IO.allowCoreThreadTimeOut(true); }
    /** The pool seen only as an Executor, so no caller can shut it down. */
    private static final Executor IO_VIEW = IO::execute;

    /** The shared pool for short, unordered jobs (Java priority 4 is Android's THREAD_PRIORITY_BACKGROUND). */
    static Executor io() { return IO_VIEW; }
    private static final Executor NET_VIEW = LANES::execute;
    /**
     * For one network call that may wait many seconds (Home Assistant, Echo, NordLynx countries): each job gets its own
     * reused thread at once, as the raw threads before did, so a slow household network never holds up io()'s short jobs.
     */
    static Executor net() { return NET_VIEW; }
    /** A new ordered lane: one job at a time, in order. {@code name} names the thread while one of its jobs runs. */
    static Lane serial(String name) { return new Lane(name, 1); }
    /** A new lane running up to {@code width} jobs at once, started in order. */
    static Lane lane(String name, int width) { return new Lane(name, width); }

    private static ThreadFactory threads(String prefix, int priority) {
        AtomicInteger count = new AtomicInteger();
        return r -> {
            Thread t = new Thread(r, prefix + "-" + count.incrementAndGet());
            t.setDaemon(true); t.setPriority(priority);
            return t;
        };
    }

    /** A screen's queue of background jobs. Closing it is final: later jobs are dropped (their Futures cancelled). */
    static final class Lane implements Executor {
        private final String name;
        private final int width;
        private final ArrayDeque<Runnable> queued = new ArrayDeque<>();
        private final Set<Thread> runners = new HashSet<>();
        private int running;
        private boolean closed, closing;

        private Lane(String name, int width) {
            if (width < 1) throw new IllegalArgumentException("width");
            this.name = name == null || name.isEmpty() ? "lane" : name;
            this.width = width;
        }

        /** Queues {@code job}; dropped when the lane is closed. */
        @Override public void execute(Runnable job) { offer(job); }

        /** Queues {@code job}; {@code cancel(true)} on the result interrupts it only while it runs, as an executor's would. */
        Future<?> submit(Runnable job) {
            FutureTask<Void> task = new FutureTask<>(job, null);
            if (!offer(task)) task.cancel(false);
            return task;
        }

        /** Drops every queued job and interrupts this lane's running ones (a screen's onDestroy). */
        void close() {
            List<Runnable> dropped;
            synchronized (this) {
                closed = true;
                dropped = new ArrayList<>(queued); queued.clear();
                for (Thread t : runners) t.interrupt();
            }
            for (Runnable r : dropped) if (r instanceof Future) ((Future<?>) r).cancel(false);
        }

        /** Takes no more jobs but lets the queued ones finish (an executor's shutdown(), not shutdownNow()). */
        synchronized void closeWhenDone() { closing = true; }

        /** True while a job of this lane is queued or running. */
        synchronized boolean busy() { return running > 0 || !queued.isEmpty(); }

        private boolean offer(Runnable job) {
            if (job == null) throw new NullPointerException("job");
            synchronized (this) {
                if (closed || closing) return false;
                queued.add(job);
                if (running >= width) return true;
                running++;
            }
            LANES.execute(this::drain);
            return true;
        }

        /** Runs queued jobs on this pool thread until there are none (or the lane is closed). */
        private void drain() {
            Thread me = Thread.currentThread();
            String was = me.getName();
            me.setName(name);
            try {
                while (true) {
                    Runnable job;
                    synchronized (this) {
                        job = closed ? null : queued.poll();
                        if (job == null) { running--; return; }
                        runners.add(me);
                    }
                    try {
                        job.run();
                    } catch (RuntimeException | Error e) {
                        // As a screen's own executor: the failure reaches the thread's handler, and the lane carries on.
                        done(me);
                        synchronized (this) { running--; }
                        restart();
                        throw e;
                    }
                    done(me);
                }
            } finally {
                me.setName(was);
            }
        }

        /** The job on {@code me} has finished: a close() that interrupted it late must not reach the next job. */
        private void done(Thread me) {
            synchronized (this) { runners.remove(me); Thread.interrupted(); }
        }

        private void restart() {
            synchronized (this) {
                if (closed || queued.isEmpty() || running >= width) return;
                running++;
            }
            LANES.execute(this::drain);
        }
    }
}
