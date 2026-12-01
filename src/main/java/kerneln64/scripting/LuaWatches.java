package kerneln64.scripting;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import org.luaj.vm2.LuaError;
import org.luaj.vm2.LuaValue;

final class LuaWatches {
    enum Type {
        U8(1), S8(1), U16(2), S16(2), U32(4), S32(4), FLOAT(4);

        final int bytes;

        Type(int bytes) {
            this.bytes = bytes;
        }

        LuaValue value(int bits) {
            return switch (this) {
                case S8 -> LuaValue.valueOf((byte) bits);
                case S16 -> LuaValue.valueOf((short) bits);
                case U32 -> LuaValue.valueOf((double) Integer.toUnsignedLong(bits));
                case FLOAT -> LuaValue.valueOf(Float.intBitsToFloat(bits));
                default -> LuaValue.valueOf(bits);
            };
        }
    }

    record Reading(String name, String current, String previous) {}

    private static final class Watch {
        final int address;
        final Type type;
        final LuaValue callback;
        int bits;
        boolean sampled;
        String previous = "";

        Watch(int address, Type type, LuaValue callback) {
            this.address = address;
            this.type = type;
            this.callback = callback;
        }
    }

    private final LinkedHashMap<String, Watch> watches = new LinkedHashMap<>();
    volatile List<Reading> readings = List.of();

    void register(String name, int address, Type type, LuaValue callback) {
        if (name.isBlank() || name.length() > 64) throw new LuaError("watch label must have 1-64 characters");
        if (watches.size() >= 32 && !watches.containsKey(name)) throw new LuaError("at most 32 watches per script");
        watches.put(name, new Watch(address, type, callback));
        publish();
    }

    void remove(String name) {
        watches.remove(name);
        publish();
    }

    void sample(LuaScripts.Session session, int frame) {
        if (watches.isEmpty()) return;
        for (var entry : List.copyOf(watches.entrySet())) {
            String name = entry.getKey();
            Watch watch = entry.getValue();
            if (watches.get(name) != watch) continue;
            int value = LuaApi.read(session, watch.address, watch.type.bytes);
            int before = watch.bits;
            boolean changed = watch.sampled && before != value;
            watch.previous = watch.sampled ? watch.type.value(before).tojstring() : "";
            watch.bits = value;
            watch.sampled = true;
            if (changed && !watch.callback.isnil()) {
                watch.callback.invoke(LuaValue.varargsOf(new LuaValue[]{
                        watch.type.value(value), watch.type.value(before), LuaValue.valueOf(frame)}));
            }
            if (session.stateRestored || session.stopRequested) return;
        }
        publish();
    }

    void reset() {
        for (Watch watch : watches.values()) {
            watch.sampled = false;
            watch.previous = "";
        }
        publish();
    }

    void clear() {
        watches.clear();
        readings = List.of();
    }

    private void publish() {
        if (watches.isEmpty()) {
            readings = List.of();
            return;
        }
        List<Reading> next = new ArrayList<>(watches.size());
        watches.forEach((name, watch) -> next.add(new Reading(name,
                watch.sampled ? watch.type.value(watch.bits).tojstring() : "", watch.previous)));
        readings = List.copyOf(next);
    }
}
