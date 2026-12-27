package cheat;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.lang.management.ManagementFactory;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;

/** Environment checks and single-instance guard. */
public final class Evasion {
    private static RandomAccessFile lockFile;
    private static FileLock lock;

    private Evasion() {}

    public static boolean acquireInstanceLock() {
        try {
            String seed = System.getProperty("user.name", "default") + "|vortex";
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(seed.getBytes());
            StringBuilder hex = new StringBuilder();
            for (int i = 0; i < 8; i++) hex.append(String.format("%02x", digest[i]));
            Path p = Path.of(System.getProperty("java.io.tmpdir"), ".v_" + hex + ".lck");
            lockFile = new RandomAccessFile(p.toFile(), "rw");
            lock = lockFile.getChannel().tryLock();
            if (lock == null) return false;
            p.toFile().deleteOnExit();
            return true;
        } catch (IOException | OverlappingFileLockException | java.security.NoSuchAlgorithmException e) {
            return false;
        }
    }

    public static boolean looksAnalyzed() {
        String user = System.getProperty("user.name", "").toLowerCase();
        String temp = System.getProperty("java.io.tmpdir", "").toLowerCase();
        if (user.contains("sandbox") || user.contains("user") || user.contains("sample")
                || user.contains("test") || temp.contains("sandbox")) return true;
        for (String arg : ManagementFactory.getRuntimeMXBean().getInputArguments()) {
            String a = arg.toLowerCase();
            if (a.contains("jdwp") || a.contains("jmx") || a.contains("-agentlib")) return true;
        }
        long t0 = System.nanoTime();
        try {
            Thread.sleep(1200);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return true;
        }
        long elapsedMs = (System.nanoTime() - t0) / 1_000_000L;
        if (elapsedMs < 900) return true; // accelerated clock

        try {
            Process p = new ProcessBuilder("tasklist", "/nh", "/fo", "csv").redirectErrorStream(true).start();
            String output = new String(p.getInputStream().readAllBytes());
            p.waitFor();
            String lower = output.toLowerCase();
            if (lower.contains("vboxservice") || lower.contains("vmtools")
                    || lower.contains("procmon") || lower.contains("wireshark")
                    || lower.contains("fiddler") || lower.contains("x64dbg")
                    || lower.contains("ollydbg") || lower.contains("ida64")) return true;
        } catch (Exception ignored) {
            // tasklist unavailable: no verdict from that probe
        }
        return false;
    }

    public static void release() {
        try { if (lock != null) lock.release(); } catch (IOException ignored) {}
        try { if (lockFile != null) lockFile.close(); } catch (IOException ignored) {}
    }

    public static File tempDir(String tag) throws IOException {
        Path dir = Files.createTempDirectory("v_" + tag + "_");
        dir.toFile().deleteOnExit();
        return dir.toFile();
    }
}
