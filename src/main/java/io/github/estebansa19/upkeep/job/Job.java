package io.github.estebansa19.upkeep.job;

import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicLong;

/** A running task somebody watches: what it is doing, how far it is, and whether they changed their mind. */
public final class Job {
    private volatile String phase = "Starting";
    private volatile boolean cancelled;
    private final AtomicLong done = new AtomicLong(), total = new AtomicLong();
    private final Signal changed;

    public Job() { this(new Signal()); }

    /** {@code changed} rings after every step. */
    public Job(Signal changed) { this.changed = changed; }

    public String phase() { return phase; }
    public long done() { return done.get(); }
    public long total() { return total.get(); }

    public void startPhase(String name, long steps) {
        checkCancelled();
        done.set(0);
        total.set(steps);
        phase = name;
        changed.ring();
    }

    public void step() {
        checkCancelled();
        done.incrementAndGet();
        changed.ring();
    }

    public void progress(long doneNow, long totalNow) {
        checkCancelled();
        done.set(doneNow);
        total.set(totalNow);
        changed.ring();
    }

    public void cancel() { cancelled = true; }

    public void checkCancelled() { if (cancelled) throw new CancellationException("Cancelled"); }
}
