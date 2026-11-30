package sosdet;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.zip.DeflaterOutputStream;

/**
 * A game save whose state was taken between steps and whose file a thread of its own writes ({@link
 * Engine#saveGameInBackground}, playtest 2026-11-29, N5). The state is a finished byte array, vanilla's save as its
 * {@code FilePutter} holds it before {@code zip}: the thread only compresses and writes those bytes, as vanilla's own
 * zipper thread does, and never reads the game. The file is written beside its name and moved there once complete, so
 * a save that is cut short never takes the name.
 */
public final class SaveWrite {

    private final Path file;
    private final long stateNanos;
    private final int bytes;
    private volatile boolean done;
    private volatile long writeNanos = -1;
    private volatile String failure;
    private final CountDownLatch finished = new CountDownLatch(1);

    private SaveWrite(Path file, long stateNanos, int bytes) {
        this.file = file;
        this.stateNanos = stateNanos;
        this.bytes = bytes;
    }

    /**
     * Writes {@code length} bytes of {@code state} to {@code file} in vanilla's save format on a new thread: the length
     * as 4 bytes, then the bytes, deflated together. {@code stateNanos}: how long taking the state took, for the logs.
     */
    static SaveWrite start(Path file, byte[] state, int length, long stateNanos) {
        if (length < 0 || length > state.length) {
            throw new IllegalArgumentException("SOSDET: a save of " + length + " bytes from a state of " + state.length);
        }
        SaveWrite w = new SaveWrite(file, stateNanos, length);
        Thread t = new Thread(() -> w.write(state, length), "SOSDET save writer");
        t.setPriority(Thread.NORM_PRIORITY - 1); // below the game's own threads: a save never slows a step
        t.start();
        return w;
    }

    private void write(byte[] state, int length) {
        long start = System.nanoTime();
        Path part = file.resolveSibling(file.getFileName() + ".part");
        try {
            Files.deleteIfExists(part);
            try (OutputStream out = Files.newOutputStream(part)) {
                write(out, state, length);
            }
            Files.move(part, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            writeNanos = System.nanoTime() - start;
        } catch (IOException | RuntimeException e) {
            // this thread's own boundary: the game thread reads the failure from done() and failure()
            failure = e.toString();
            try {
                Files.deleteIfExists(part);
            } catch (IOException ignored) {
                failure += "; the partial file " + part + " is still there";
            }
        } finally {
            done = true;
            finished.countDown();
        }
    }

    /** Vanilla's save format ({@code FilePutter.zip}): the length, then the bytes, each flushed, deflated. */
    static void write(OutputStream out, byte[] state, int length) throws IOException {
        DeflaterOutputStream defl = new DeflaterOutputStream(out, true);
        defl.write(new byte[] {(byte) (length >>> 24), (byte) (length >>> 16), (byte) (length >>> 8), (byte) length});
        defl.flush();
        defl.write(state, 0, length);
        defl.flush();
        defl.finish();
    }

    /** Whether the thread is done, the file written or failed. */
    public boolean done() {
        return done;
    }

    /** Waits at most {@code millis} for the thread to be done; whether it is (a session's end, which must not leave a save half written). */
    public boolean await(long millis) throws InterruptedException {
        return finished.await(millis, TimeUnit.MILLISECONDS);
    }

    /** Once done: why the file couldn't be written, or null when it is. */
    public String failure() {
        return failure;
    }

    public Path file() {
        return file;
    }

    /** The save's uncompressed size. */
    public int bytes() {
        return bytes;
    }

    /** How long taking the state took on the game thread, in milliseconds. */
    public double stateMillis() {
        return stateNanos / 1e6;
    }

    /** Once done and written: how long the thread took, in milliseconds; -1 before or after a failure. */
    public double writeMillis() {
        return writeNanos < 0 ? -1 : writeNanos / 1e6;
    }
}
