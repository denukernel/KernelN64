package kerneln64.scripting;

import java.io.*;
import java.nio.file.*;
import java.util.ArrayList;
import java.util.HexFormat;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.zip.CRC32;
import kerneln64.Main;
import org.luaj.vm2.LuaError;
import plugin.ControllerPlugin.Buttons;

/** Records the ordered controller reads delivered by the standard PIF path. */
public final class LuaMovies {
    private static final int MAX_POLLS = 60_000;
    private static LuaMovies recorder;
    private static volatile Playback playback;

    private static final int MAGIC = 0x4B364D56;
    private static final int VERSION = 1;
    private static final int MAX_STATE = 32 * 1024 * 1024;
    private static final int CHECK_INTERVAL = 60;
    private static final int MAX_VI = 10_800;
    private record Poll(int vi, int port, int buttons, long checksum) {}
    private record Settings(boolean cached, int ram, String graphics, String audio, String input) {
        static Settings current() {
            return new Settings(Main.cpu.usesCachedInterpreter(), Main.mem.RDRAM.capacity(),
                pluginName(Main.video.gfxPlugin), pluginName(Main.audio.audioPlugin), pluginName(Main.pif.controllerPlugin));
        }
        private static String pluginName(Object plugin) { return plugin == null ? "none" : plugin.getClass().getName(); }
        void write(DataOutputStream out) throws IOException {
            out.writeBoolean(cached); out.writeInt(ram); out.writeUTF(graphics); out.writeUTF(audio); out.writeUTF(input);
        }
        static Settings read(DataInputStream in) throws IOException {
            return new Settings(in.readBoolean(), in.readInt(), in.readUTF(), in.readUTF(), in.readUTF());
        }
    }

    private static final class Playback {
        final LuaMovies movie;
        final int startFrame;
        int index;
        volatile boolean abortRequested;

        Playback(LuaMovies movie) {
            this.movie = movie;
            startFrame = Main.video.currentFrame;
        }
    }

    private final ArrayList<Poll> polls = new ArrayList<>();
    private final LuaScripts.Session session;
    private byte[] state;
    private String romHash;
    private Settings settings;
    private int startFrame;
    private int lastCheckpoint;
    private boolean portable = true;
    private String status = "empty";

    LuaMovies(LuaScripts.Session session) {
        this.session = session;
    }

    void record() {
        if (recorder != null || playback != null) throw new LuaError("another recording or playback is active");
        byte[] captured = session.checkpoints.take(session);
        discard();
        state = captured;
        romHash = Main.currentRomHash;
        startFrame = Main.video.currentFrame;
        settings = Settings.current();
        lastCheckpoint = -CHECK_INTERVAL;
        portable = true;
        recorder = this;
        status = "recording";
    }

    void play() {
        if (recorder != null || playback != null) throw new LuaError("another recording or playback is active");
        if (state == null || polls.isEmpty()) throw new LuaError("record controller input first");
        if (!romHash.equals(Main.currentRomHash)) throw new LuaError("recording belongs to a different ROM");
        if (portable && !settings.equals(Settings.current())) throw new LuaError("recording requires matching CPU, RAM and plugins");
        LuaCheckpoints.apply(session, state);
        playback = new Playback(this);
        status = "playing";
    }

    String status() {
        return status;
    }

    void stop() {
        if (recorder == this) endRecording(polls.isEmpty() ? "empty" : "recorded");
        if (playback != null && playback.movie == this) endPlayback("stopped");
    }

    private void endRecording(String reason) {
        recorder = null;
        status = reason;
        if (polls.isEmpty()) discard();
    }

    void discard() {
        stopPlayback();
        if (recorder == this) recorder = null;
        if (state != null) session.checkpoints.release(state);
        state = null;
        romHash = null;
        settings = null;
        polls.clear();
        status = "empty";
    }

    private void stopPlayback() {
        if (playback != null && playback.movie == this) endPlayback("stopped");
    }

    public static boolean abortPlayback() {
        Playback active = playback;
        if (active == null) return false;
        active.abortRequested = true;
        LuaScripts.wake();
        return true;
    }

    static void stateRestored() {
        if (recorder != null) recorder.endRecording("recording interrupted by state load");
        if (playback != null) endPlayback("playback interrupted by state load");
    }

    private static void endPlayback(String reason) {
        Playback active = playback;
        active.movie.status = reason;
        playback = null;
        LuaScripts.log(active.movie.session, reason);
    }

    private static long guestChecksum() {
        CRC32 crc = new CRC32();
        var cpu = Main.cpu;
        var ram = Main.mem.RDRAM.duplicate();
        crc.update(ram.clear());
        var registers = java.nio.ByteBuffer.allocate(4 + (32 + 2) * Long.BYTES);
        registers.putInt(cpu.pc).putLong(cpu.HI).putLong(cpu.LO);
        for (long value : cpu.GPR) registers.putLong(value);
        crc.update(registers.array());
        return crc.getValue();
    }

    private static byte[] sha256(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(data);
        } catch (NoSuchAlgorithmException error) {
            throw new AssertionError(error);
        }
    }

    void exportFile(Path file) throws IOException {
        if (recorder == this || playback != null && playback.movie == this)
            throw new IOException("Stop recording or playback before exporting");
        if (state == null || polls.isEmpty()) throw new IOException("Record controller input before exporting");
        if (!portable) throw new IOException("Core settings or plugins changed during the recording");
        Path destination = file.toAbsolutePath();
        Path temp = Files.createTempFile(destination.getParent(), "kerneln64-movie-", ".tmp");
        try {
            try (var out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(temp)))) {
                out.writeInt(MAGIC); out.writeInt(VERSION); out.writeUTF(romHash);
                settings.write(out);
                out.writeInt(state.length); out.write(sha256(state)); out.write(state);
                out.writeInt(polls.size());
                for (Poll poll : polls) {
                    out.writeInt(poll.vi); out.writeByte(poll.port); out.writeInt(poll.buttons); out.writeLong(poll.checksum);
                }
            }
            try {
                Files.move(temp, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException error) {
                Files.move(temp, destination, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    void importFile(Path file) throws IOException {
        if (recorder != null || playback != null) throw new IOException("Stop active recording or playback first");
        if (Files.size(file) > MAX_STATE + 17L * MAX_POLLS + 300_000) throw new IOException("Replay file is too large");
        byte[] importedState;
        String importedHash;
        Settings importedSettings;
        var importedPolls = new ArrayList<Poll>();
        try (var in = new DataInputStream(new BufferedInputStream(Files.newInputStream(file)))) {
            if (in.readInt() != MAGIC || in.readInt() != VERSION) throw new IOException("Unsupported replay format");
            importedHash = in.readUTF();
            if (!importedHash.equals(Main.currentRomHash)) throw new IOException("Replay belongs to a different ROM");
            importedSettings = Settings.read(in);
            int length = in.readInt();
            if (length <= 0 || length > MAX_STATE) throw new IOException("Invalid replay state size");
            byte[] hash = new byte[32];
            in.readFully(hash);
            importedState = new byte[length];
            in.readFully(importedState);
            if (!MessageDigest.isEqual(hash, sha256(importedState)))
                throw new IOException("Replay starting state checksum differs: " + HexFormat.of().formatHex(hash));
            int count = in.readInt();
            if (count < 1 || count > MAX_POLLS) throw new IOException("Invalid replay poll count");
            int previous = 0;
            for (int i = 0; i < count; i++) {
                Poll poll = new Poll(in.readInt(), in.readUnsignedByte(), in.readInt(), in.readLong());
                if (poll.vi < previous || poll.vi > MAX_VI || poll.port > 3 || poll.checksum < -1 || poll.checksum > 0xffffffffL)
                    throw new IOException("Invalid replay poll " + i);
                importedPolls.add(poll);
                previous = poll.vi;
            }
            if (in.read() != -1) throw new IOException("Unexpected trailing replay data");
        }
        session.checkpoints.replace(state, importedState);
        state = importedState;
        polls.clear();
        polls.addAll(importedPolls);
        romHash = importedHash;
        settings = importedSettings;
        portable = true;
        status = "imported";
    }

    static void service(int frame) {
        if (recorder != null && frame - recorder.startFrame > MAX_VI)
            recorder.endRecording("recorded at the VI limit");
        Playback active = playback;
        if (active == null) return;
        if (active.movie.portable && !active.movie.settings.equals(Settings.current())) {
            endPlayback("playback stopped: core settings or plugins changed");
        } else if (active.abortRequested || active.movie.session.stopRequested) {
            endPlayback("playback aborted");
        } else if (frame - active.startFrame > active.movie.polls.get(active.index).vi) {
            endPlayback("playback stopped at VI " + active.movie.polls.get(active.index).vi + ": expected controller poll did not arrive");
        }
    }

    static void poll(int port, Buttons keys) {
        if (recorder == null && playback == null) return;
        int frame = Main.video.currentFrame;
        service(frame);
        if (recorder != null && !recorder.session.stopRequested) {
            int relative = frame - recorder.startFrame;
            long checksum = -1;
            if (relative - recorder.lastCheckpoint >= CHECK_INTERVAL) {
                checksum = guestChecksum();
                recorder.lastCheckpoint = relative;
            }
            if (recorder.portable && !recorder.settings.equals(Settings.current())) recorder.portable = false;
            recorder.polls.add(new Poll(relative, port, keys.value, checksum));
            if (recorder.polls.size() == MAX_POLLS) recorder.endRecording("recorded at the poll limit");
        }
        Playback active = playback;
        if (active == null) return;
        Poll expected = active.movie.polls.get(active.index);
        if (expected.port != port || expected.vi != frame - active.startFrame) {
            endPlayback("playback stopped at VI " + (frame - active.startFrame) + ": controller poll timing or port differs");
            return;
        }
        if (expected.checksum != -1 && guestChecksum() != expected.checksum) {
            endPlayback("playback diverged at VI " + expected.vi + " (guest checksum checkpoint)");
            return;
        }
        keys.value = expected.buttons;
        if (++active.index == active.movie.polls.size()) endPlayback("playback finished");
    }
}
