package com.termux.terminal;

import android.os.ParcelFileDescriptor;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * A process whose standard input, output and error are connected to a pseudoterminal.
 *
 * <p>This is a small public wrapper around the native PTY support used by
 * {@link TerminalSession}. Unlike {@link ProcessBuilder} it gives the child a real
 * terminal, so tools that inspect their descriptors (for example {@code tty}) behave
 * as they do in an interactive terminal session.</p>
 *
 * <p>The returned input stream is the master side of the PTY. It must be drained
 * while the process runs, otherwise the child can block once the PTY buffer fills.
 * Closing the stream closes the master and sends a hangup to the child session.</p>
 */
public final class PtyProcess implements Closeable {

    private static final int DEFAULT_ROWS = 24;
    private static final int DEFAULT_COLUMNS = 80;

    private final int pid;
    private final InputStream input;
    private final CountDownLatch exited = new CountDownLatch(1);

    private volatile int exitCode;
    private volatile boolean closed;

    private PtyProcess(int pid, int masterFd) {
        this.pid = pid;
        ParcelFileDescriptor master = ParcelFileDescriptor.adoptFd(masterFd);
        this.input = new ParcelFileDescriptor.AutoCloseInputStream(master);

        Thread waiter = new Thread(() -> {
            int code = JNI.waitFor(pid);
            exitCode = code;
            exited.countDown();
        }, "PtyProcessWaiter[pid=" + pid + "]");
        waiter.setDaemon(true);
        waiter.start();
    }

    /**
     * Start {@code command} on a new pseudoterminal.
     *
     * <p>The child receives the PTY slave as stdin, stdout and stderr, and is made a
     * session leader with that PTY as its controlling terminal.</p>
     */
    public static PtyProcess start(String command, String cwd, String[] args, String[] env) throws IOException {
        int[] pid = new int[1];
        int masterFd;
        try {
            masterFd = JNI.createSubprocess(command, cwd, args, env, pid,
                DEFAULT_ROWS, DEFAULT_COLUMNS, 0, 0);
        } catch (RuntimeException e) {
            throw new IOException("Cannot create PTY process", e);
        }
        if (masterFd < 0 || pid[0] <= 0) {
            if (masterFd >= 0) JNI.close(masterFd);
            throw new IOException("Cannot create PTY process");
        }
        return new PtyProcess(pid[0], masterFd);
    }

    public int getPid() {
        return pid;
    }

    /** The master side of the PTY, carrying the child's stdout and stderr. */
    public InputStream getInputStream() {
        return input;
    }

    /** Wait indefinitely for the process to exit. */
    public int waitFor() throws InterruptedException {
        exited.await();
        return exitCode;
    }

    /**
     * Wait up to the given timeout for the process to exit.
     *
     * @return the exit status, or {@code null} if the process is still running.
     */
    public Integer waitFor(long timeout, TimeUnit unit) throws InterruptedException {
        return exited.await(timeout, unit) ? exitCode : null;
    }

    public boolean isAlive() {
        return exited.getCount() != 0;
    }

    /** Send SIGKILL to the direct child. */
    public void destroy() {
        if (!isAlive()) return;
        try {
            Os.kill(pid, OsConstants.SIGKILL);
        } catch (ErrnoException ignored) {
        }
    }

    /** Close the PTY master. Idempotent. */
    @Override
    public void close() {
        if (closed) return;
        closed = true;
        try {
            input.close();
        } catch (IOException ignored) {
        }
    }
}
