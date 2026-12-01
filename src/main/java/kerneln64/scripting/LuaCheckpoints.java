package kerneln64.scripting;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.HashMap;
import java.util.Map;
import kerneln64.state.Rewind;
import kerneln64.state.SaveStates;
import org.luaj.vm2.LuaError;

final class LuaCheckpoints {
    private static final int SCRIPT_BYTES = 32 * 1024 * 1024;
    private static final int TOTAL_BYTES = 96 * 1024 * 1024;
    private static int totalBytes;
    private final Map<Integer, byte[]> states = new HashMap<>();
    private int nextId;
    private int bytes;

    int capture(LuaScripts.Session session) {
        if (states.size() >= 4) throw new LuaError("at most four checkpoints per script");
        byte[] state = take(session);
        int id = ++nextId;
        states.put(id, state);
        return id;
    }

    void restore(LuaScripts.Session session, int id) {
        byte[] state = states.get(id);
        if (state == null) throw new LuaError("unknown checkpoint");
        apply(session, state);
    }

    boolean release(int id) {
        byte[] state = states.remove(id);
        if (state == null) return false;
        release(state);
        return true;
    }

    byte[] take(LuaScripts.Session session) {
        byte[][] result = new byte[1][];
        session.budget.hostIo(() -> {
            try {
                result[0] = SaveStates.capture();
            } catch (IOException error) {
                throw new UncheckedIOException(error);
            }
        });
        return retain(result[0]);
    }

    byte[] retain(byte[] state) {
        if (state.length > SCRIPT_BYTES - bytes || state.length > TOTAL_BYTES - totalBytes) {
            throw new LuaError("in-memory state storage is full");
        }
        bytes += state.length;
        totalBytes += state.length;
        return state;
    }

    void replace(byte[] old, byte[] next) {
        int delta = next.length - (old == null ? 0 : old.length);
        if (delta > SCRIPT_BYTES - bytes || delta > TOTAL_BYTES - totalBytes)
            throw new LuaError("in-memory state storage is full");
        bytes += delta;
        totalBytes += delta;
    }

    static void apply(LuaScripts.Session session, byte[] state) {
        session.budget.hostIo(() -> {
            try {
                SaveStates.restore(state);
                Rewind.clear();
            } catch (IOException error) {
                throw new UncheckedIOException(error);
            }
        });
    }

    void release(byte[] state) {
        bytes -= state.length;
        totalBytes -= state.length;
    }

    void clear() {
        totalBytes -= bytes;
        bytes = 0;
        states.clear();
    }
}
