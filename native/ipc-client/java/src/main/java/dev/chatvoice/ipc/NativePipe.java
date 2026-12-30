package dev.chatvoice.ipc;

import java.io.File;
import java.io.IOException;

/** JNI binding to chatvoice-ipc.dll (Windows named pipes, overlapped I/O). */
public final class NativePipe {
    private static boolean loaded;

    private NativePipe() {}

    /** Loads chatvoice-ipc.dll once. Must be compiled for Java 8 (JNI ABI is stable). */
    public static synchronized void load(String dllPath) {
        if (loaded) {
            return;
        }
        File dll = new File(dllPath);
        if (!dll.isFile()) {
            throw new IllegalStateException("chatvoice-ipc.dll not found: " + dll.getAbsolutePath());
        }
        System.load(dll.getAbsolutePath());
        loaded = true;
    }

    public static synchronized boolean isLoaded() {
        return loaded;
    }

    public static long connect(String pipeName, int timeoutMs) throws IOException {
        return nativeConnect(pipeName, timeoutMs);
    }

    public static void readExact(long handle, byte[] buffer, int offset, int length) throws IOException {
        nativeReadExact(handle, buffer, offset, length);
    }

    public static void writeAll(long handle, byte[] data, int offset, int length, int timeoutMs)
            throws IOException {
        nativeWriteAll(handle, data, offset, length, timeoutMs);
    }

    public static void close(long handle) {
        if (handle != 0L) {
            nativeClose(handle);
        }
    }

    private static native long nativeConnect(String pipeName, int timeoutMs) throws IOException;

    private static native void nativeReadExact(long handle, byte[] buffer, int offset, int length)
            throws IOException;

    private static native void nativeWriteAll(long handle, byte[] data, int offset, int length, int timeoutMs)
            throws IOException;

    private static native void nativeClose(long handle);
}
