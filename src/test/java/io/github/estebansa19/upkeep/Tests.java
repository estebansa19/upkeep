package io.github.estebansa19.upkeep;

import io.github.estebansa19.upkeep.region.InflateTest;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;

/** Runs every static method of the classes below that takes nothing. No test library needed, so building needs only a JDK. */
public final class Tests {
    private static final List<Class<?>> CLASSES = List.of(FormatTest.class, InflateTest.class, PngTest.class, SelectionTest.class, ScanTest.class, SuggestionTest.class,
        CheckTest.class, WorldCopyTest.class, SharpBordersTest.class, GameTest.class, WebTest.class, MainTest.class);

    private static Path temp;
    private static final AtomicInteger folders = new AtomicInteger();

    public static void main(String[] args) throws Exception {
        temp = Files.createTempDirectory("upkeep-tests");
        AtomicInteger passed = new AtomicInteger(), failed = new AtomicInteger();
        CLASSES.parallelStream().forEach(c -> Arrays.stream(c.getDeclaredMethods()).filter(Tests::isTest).sorted(Comparator.comparing(Method::getName)).forEach(m -> {
            String name = c.getSimpleName() + "." + m.getName();
            try {
                m.setAccessible(true); // also in other packages
                m.invoke(null);
                passed.incrementAndGet();
                System.out.println("PASS " + name);
            } catch (InvocationTargetException e) {
                failed.incrementAndGet();
                StringWriter trace = new StringWriter();
                e.getCause().printStackTrace(new PrintWriter(trace));
                System.out.println("FAIL " + name + "\n" + trace);
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(e);
            }
        }));
        try {
            deleteTree(temp);
        } catch (IOException e) { // Windows doesn't delete a file that is still open
            failed.incrementAndGet();
            System.out.println("FAIL cleaning up: " + e);
        }
        System.out.println(passed + " passed, " + failed + " failed");
        System.exit(failed.get() == 0 && passed.get() > 0 ? 0 : 1);
    }

    private static boolean isTest(Method m) {
        return Modifier.isStatic(m.getModifiers()) && !Modifier.isPrivate(m.getModifiers()) && m.getParameterCount() == 0 && !m.isSynthetic();
    }

    /** A new empty folder, deleted when the tests end. */
    static Path folder() throws IOException { return Files.createDirectories(temp.resolve(String.valueOf(folders.incrementAndGet()))); }

    private static void deleteTree(Path folder) throws IOException {
        Files.walkFileTree(folder, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes a) throws IOException {
                file.toFile().setWritable(true);
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException e) throws IOException {
                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    // ------------------------------------------------------------------ checks

    public static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }

    public static void same(Object expected, Object actual, String what) {
        if (!Objects.equals(expected, actual)) throw new AssertionError(what + ": expected " + expected + " but got " + actual);
    }

    @FunctionalInterface
    interface Action { void run() throws Exception; }

    /** The message of the error {@code action} must fail with. */
    static String failure(Action action) {
        try {
            action.run();
        } catch (Exception e) {
            return String.valueOf(e.getMessage());
        }
        throw new AssertionError("it did not fail");
    }
}
