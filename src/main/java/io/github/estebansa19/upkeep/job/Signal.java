package io.github.estebansa19.upkeep.job;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/** Wakes up whoever waits for something to change, so nobody has to look again and again. */
public final class Signal {
    private final ReentrantLock lock = new ReentrantLock();
    private final Condition changed = lock.newCondition();
    private long changes;

    public void ring() {
        lock.lock();
        try {
            changes++;
            changed.signalAll();
        } finally {
            lock.unlock();
        }
    }

    /** Waits until there were more than {@code seen} changes, or this long. Returns how many there were. */
    public long await(long seen, long milliseconds) throws InterruptedException {
        lock.lock();
        try {
            for (long left = TimeUnit.MILLISECONDS.toNanos(milliseconds); changes <= seen && left > 0; ) left = changed.awaitNanos(left);
            return changes;
        } finally {
            lock.unlock();
        }
    }
}
