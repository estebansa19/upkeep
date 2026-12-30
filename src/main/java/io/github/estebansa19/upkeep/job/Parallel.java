package io.github.estebansa19.upkeep.job;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** Runs file work on all cores. Unlike a parallel stream, it never returns while a worker is still writing, not even after an error. */
public final class Parallel {
    private Parallel() {}

    @FunctionalInterface
    public interface Work<T> { void run(T item) throws IOException; }

    /** Runs {@code work} for every item. After the first failure no new items start, and that failure is thrown. */
    public static <T> void forEach(List<T> items, Work<T> work) throws IOException {
        AtomicInteger next = new AtomicInteger();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Runnable worker = () -> {
            for (int i; failure.get() == null && (i = next.getAndIncrement()) < items.size(); ) {
                try {
                    work.run(items.get(i));
                } catch (Throwable e) { // also when the memory is full: the item isn't done
                    failure.compareAndSet(null, e);
                }
            }
        };
        List<Thread> threads = new ArrayList<>();
        for (int n = Math.min(items.size(), Runtime.getRuntime().availableProcessors()); n > 0; n--) {
            Thread t = new Thread(worker, "worker-" + n);
            t.setDaemon(true);
            t.start();
            threads.add(t);
        }
        boolean interrupted = false;
        for (Thread t : threads)
            while (t.isAlive()) {
                try { t.join(); } catch (InterruptedException e) { interrupted = true; }
            }
        if (interrupted) Thread.currentThread().interrupt();
        if (failure.get() instanceof IOException e) throw e;
        if (failure.get() instanceof RuntimeException e) throw e;
        if (failure.get() instanceof Error e) throw e;
    }
}
