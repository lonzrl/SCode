package com.scode.ide;

import android.util.Log;

/** A single pseudo terminal backed session running a native process. */
public class TerminalSession {

    public interface Listener {
        void onData(String base64);

        void onExit(int exitCode);
    }

    static {
        System.loadLibrary("scodepotty");
    }

    private static native int nativeStartPty(String[] argv, String[] env, String cwd, int[] pidOut);

    private static native int nativeRead(int fd, byte[] buffer);

    private static native int nativeWrite(int fd, byte[] buffer, int length);

    private static native int nativeSetSize(int fd, int rows, int cols);

    private static native int nativeClose(int fd);

    private static native int nativeWaitPid(int pid);

    private static native int nativeKill(int pid, int signal);

    private int fd = -1;
    private int pid = -1;
    private volatile boolean running;
    private Thread readerThread;
    private Thread waitThread;
    private Listener listener;

    public synchronized boolean isRunning() {
        return running;
    }

    public int pid() {
        return pid;
    }

    public synchronized boolean start(String[] argv, String[] env, String cwd, Listener listener) {
        if (running) stop();
        this.listener = listener;
        int[] pidOut = new int[1];
        int master = nativeStartPty(argv, env, cwd, pidOut);
        if (master < 0) {
            Log.e("SCode", "pty start failed for " + argv[0]);
            return false;
        }
        fd = master;
        pid = pidOut[0];
        running = true;
        nativeSetSize(fd, 30, 100);

        readerThread = new Thread(() -> {
            byte[] buf = new byte[8192];
            while (running) {
                int n = nativeRead(fd, buf);
                if (n <= 0) break;
                if (listener != null) listener.onData(Util.base64(buf, n));
            }
            finish();
        }, "pty-reader");
        readerThread.setDaemon(true);
        readerThread.start();

        waitThread = new Thread(() -> {
            int code = nativeWaitPid(pid);
            finishWith(code);
        }, "pty-waiter");
        waitThread.setDaemon(true);
        waitThread.start();
        return true;
    }

    private void finishWith(int code) {
        boolean notify;
        synchronized (this) {
            notify = running;
            running = false;
        }
        if (fd >= 0) {
            nativeClose(fd);
            fd = -1;
        }
        if (notify && listener != null) listener.onExit(code);
    }

    private void finish() {
        finishWith(0);
    }

    public synchronized void write(byte[] data) {
        if (fd < 0) return;
        nativeWrite(fd, data, data.length);
    }

    public synchronized void resize(int rows, int cols) {
        if (fd < 0) return;
        nativeSetSize(fd, Math.max(rows, 1), Math.max(cols, 1));
    }

    public synchronized void stop() {
        running = false;
        if (pid > 0) {
            nativeKill(pid, 9);
            pid = 0;
        }
        if (fd >= 0) {
            nativeClose(fd);
            fd = -1;
        }
    }
}
