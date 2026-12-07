package sosdet.ext;

import java.io.IOException;

import snake2d.util.file.FileGetter;
import snake2d.util.file.FilePutter;

/**
 * How the engine frames a mod's section ({@link ModSection}) in a save: its own format number, the mod's data, an end
 * marker. The marker catches a mod that reads less or more than it wrote, and keeps the mod's last value off the
 * file's last 8 bytes (vanilla's {@code FileGetter.d} refuses those). Engine use only.
 */
public final class SectionFrame {

    /** 1: the first. */
    static final int FORMAT = 1;
    private static final int END = 0x53444d53; // "SDMS"

    private SectionFrame() {
    }

    public static void save(String key, ModSection section, FilePutter file) {
        file.i(FORMAT);
        section.save(file);
        file.i(END);
    }

    /** Reads a framed section into {@code section}; throws, naming the key, on any other bytes. */
    public static void load(String key, ModSection section, FileGetter file) throws IOException {
        int format = file.i();
        if (format != FORMAT) {
            throw new IOException("SOSDET: mod section " + key + " of frame format " + format + ", this engine reads "
                    + FORMAT);
        }
        section.load(file);
        if (file.i() != END) {
            throw new IOException("SOSDET: mod section " + key + " read other than it wrote (no end marker after it)");
        }
    }
}
