package com.scenicface.gate.store;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.scenicface.gate.config.AppProperties;
import com.scenicface.gate.model.GateConfig;
import com.scenicface.gate.model.Mode;
import com.scenicface.gate.model.StateData;
import com.scenicface.gate.model.Thresholds;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.function.Supplier;

/**
 * In-memory state with a JSON file backing store.
 *
 * <p>All access is guarded by this object's monitor: reads use {@link #read(Supplier)} and
 * mutating operations use {@link #transaction(Supplier)}. A transaction deep-copies the state
 * first and restores that copy if any RuntimeException/Error is thrown, so a failed persist can
 * never leak a mutated count or a half-written record. Callers invoke {@link #save()} inside a
 * transaction after all mutations; every save writes a temp file in the same directory and then
 * moves it over state.json (ATOMIC_MOVE where the filesystem supports it).</p>
 *
 * <p>The state file may contain embeddings; it is never logged. Only the raw API objects that
 * are explicitly mapped by the services leave this class.</p>
 */
@Component
public class StateStore {

    private final Path stateFile;
    private final ObjectMapper mapper;
    private StateData state;

    public StateStore(AppProperties properties, ObjectMapper mapper) {
        this.mapper = mapper;
        this.stateFile = Path.of(properties.getStateFile()).toAbsolutePath().normalize();
        loadOrInitialize();
    }

    public Path getStateFile() {
        return stateFile;
    }

    /** Must only be called while holding this store's monitor (inside read/transaction). */
    public StateData state() {
        return state;
    }

    private void loadOrInitialize() {
        if (Files.exists(stateFile)) {
            try {
                byte[] bytes = Files.readAllBytes(stateFile);
                if (bytes.length == 0) {
                    throw new IOException("状态文件为空");
                }
                StateData loaded = mapper.readValue(bytes, StateData.class);
                normalize(loaded);
                this.state = loaded;
                return;
            } catch (IOException | RuntimeException e) {
                throw new IllegalStateException("无法加载状态文件 " + stateFile + ": " + e.getMessage(), e);
            }
        }
        StateData fresh = new StateData();
        fresh.setConfig(initialConfig(Instant.now()));
        this.state = fresh;
        try {
            writeState(fresh);
        } catch (IOException e) {
            throw new IllegalStateException("无法初始化状态文件 " + stateFile, e);
        }
    }

    private void normalize(StateData loaded) {
        if (loaded == null) {
            throw new IllegalStateException("状态文件内容为空");
        }
        if (loaded.getEnrollments() == null) {
            loaded.setEnrollments(new ArrayList<>());
        }
        if (loaded.getAudits() == null) {
            loaded.setAudits(new ArrayList<>());
        }
        if (loaded.getVerifications() == null) {
            loaded.setVerifications(new ArrayList<>());
        }
        if (loaded.getSchemaVersion() <= 0) {
            loaded.setSchemaVersion(1);
        }
        if (loaded.getConfig() == null) {
            loaded.setConfig(initialConfig(Instant.now()));
        }
    }

    public static GateConfig initialConfig(Instant now) {
        return new GateConfig(Mode.ONE_TO_ONE, Thresholds.defaults(), 1L, now, "system");
    }

    /** Serialized read access. The supplier runs under the same monitor as transactions. */
    public synchronized <T> T read(Supplier<T> action) {
        return action.get();
    }

    /**
     * Serialized mutating access. The state is deep-copied before the action; if the action or
     * the subsequent save() throws, the in-memory state is restored to that copy.
     */
    public synchronized <T> T transaction(Supplier<T> action) {
        StateData backup = deepCopy();
        try {
            return action.get();
        } catch (RuntimeException | Error e) {
            state = backup;
            throw e;
        }
    }

    private StateData deepCopy() {
        try {
            return mapper.readValue(mapper.writeValueAsBytes(state), StateData.class);
        } catch (IOException e) {
            throw new IllegalStateException("无法复制内存状态", e);
        }
    }

    /** Atomically persist the current in-memory state. Call only inside a transaction. */
    public synchronized void save() {
        try {
            writeState(state);
        } catch (IOException e) {
            throw new IllegalStateException("状态持久化失败", e);
        }
    }

    private void writeState(StateData data) throws IOException {
        Path parent = stateFile.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        byte[] bytes = mapper.writeValueAsBytes(data);
        Path tmp = Files.createTempFile(parent, stateFile.getFileName().toString() + ".", ".tmp");
        boolean moved = false;
        try {
            try (FileChannel channel = FileChannel.open(tmp,
                    StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
                channel.force(true);
            }
            try {
                Files.move(tmp, stateFile,
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, stateFile, StandardCopyOption.REPLACE_EXISTING);
            }
            moved = true;
        } finally {
            if (!moved) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException ignored) {
                    // best-effort cleanup of the temp file
                }
            }
        }
    }
}
