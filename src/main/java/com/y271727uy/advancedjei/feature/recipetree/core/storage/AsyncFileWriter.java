package com.y271727uy.advancedjei.feature.recipetree.core.storage;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Serialized background writer for client configuration files.
 * Rapid edits to the same path coalesce so only the latest snapshot hits disk.
 */
public final class AsyncFileWriter {
    private static final System.Logger LOG = System.getLogger(AsyncFileWriter.class.getName());
    private static final Map<Path, String> PENDING = new ConcurrentHashMap<>();
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "AdvancedJEI-ConfigIO");
        thread.setDaemon(true);
        return thread;
    });

    static {
        Runtime.getRuntime().addShutdownHook(new Thread(AsyncFileWriter::flush, "AdvancedJEI-ConfigIO-Flush"));
    }

    private AsyncFileWriter() {
    }

    public static void writeUtf8(Path target, String content) {
        if (target == null || content == null) return;
        Path path = target.toAbsolutePath().normalize();
        if (PENDING.put(path, content) == null) {
            EXECUTOR.execute(() -> drain(path));
        }
    }

    /** Waits for all queued writes to finish so a subsequent read or shutdown sees the latest state. */
    public static void flush() {
        try {
            EXECUTOR.submit(() -> {
                for (Path path : PENDING.keySet()) {
                    drain(path);
                }
            }).get(5, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | TimeoutException | RuntimeException ignored) {
        }
    }

    private static void drain(Path path) {
        String payload = PENDING.remove(path);
        if (payload == null) return;
        writeAtomically(path, payload);
        // If another write arrived while this write ran, drain it immediately on this worker.
        if (PENDING.containsKey(path)) {
            EXECUTOR.execute(() -> drain(path));
        }
    }

    private static void writeAtomically(Path file, String content) {
        Path parent = file.getParent();
        Path temp = null;
        try {
            if (parent != null) {
                Files.createDirectories(parent);
            }
            temp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.writeString(temp, content, StandardCharsets.UTF_8);
            try {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
            }
            temp = null;
        } catch (IOException | RuntimeException error) {
            LOG.log(System.Logger.Level.WARNING, "Failed to save {0}: {1}", file, error.getMessage());
        } finally {
            if (temp != null) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException ignored) {
                }
            }
        }
    }
}
