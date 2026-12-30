package io.github.estebansa19.upkeep.job;

import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;

/** A job running in the background, and how it ended. */
public final class Task {
    @FunctionalInterface
    public interface Work { Object run(Job job) throws Exception; }

    /** What the page shows. {@code result} and {@code error} stay null until it ends; both are null after cancelling. */
    public record State(int id, String phase, long done, long total, boolean running, Object result, String error) {}

    private static final AtomicInteger started = new AtomicInteger();

    public final int id = started.incrementAndGet();
    private final Signal changed;
    private final Job job;
    private volatile boolean running = true;
    private volatile Object result;
    private volatile String error;

    private Task(Signal changed) {
        this.changed = changed;
        this.job = new Job(changed);
    }

    /** {@code changed} rings whenever the state does. */
    public static Task start(String name, Signal changed, Work work) {
        Task task = new Task(changed);
        Thread thread = new Thread(() -> task.run(work), name);
        thread.setDaemon(true);
        thread.start();
        return task;
    }

    private void run(Work work) {
        try {
            result = work.run(job);
        } catch (CancellationException e) {
            // somebody asked for it: nothing to report
        } catch (Exception | OutOfMemoryError e) {
            error = e.getMessage() == null ? e.toString() : e.getMessage();
        } finally {
            running = false;
            changed.ring();
        }
    }

    public boolean running() { return running; }

    public void cancel() { job.cancel(); }

    public State state() { return new State(id, job.phase(), job.done(), job.total(), running, result, error); }
}
