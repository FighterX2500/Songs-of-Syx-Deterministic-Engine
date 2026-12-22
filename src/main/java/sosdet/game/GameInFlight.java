package sosdet.game;

import java.io.IOException;

import game.save.Savable;
import snake2d.util.file.FileGetter;
import snake2d.util.file.FilePutter;
import sosdet.report.CityReport;

/**
 * What this PC's city sent to the world that no world has applied yet, such as supplies put into an army's stock: the
 * city gave it, so without this a campaign save loses it. Saved with the city only, as every PC saves its own city at the
 * same step; the session sends it again in the city's first report after the load. A save without the section, or another
 * player's (a newcomer starts from the host's), sends nothing; nor does one from a build whose city reports have another
 * format, as the kinds of input may mean something else there.
 */
public final class GameInFlight extends Savable {

    static final String KEY = "SOSDET_IN_FLIGHT";
    private static final int VERSION = 1;
    private static final byte[] NOTHING = new byte[0];

    private int slot = -1;
    private byte[] state = NOTHING;

    GameInFlight() {
        super(KEY);
    }

    @Override
    protected void save(FilePutter file) {
        byte[] b = sosdet.Hooks.inFlightOut();
        file.i(VERSION);
        file.i(CityReport.PROTOCOL_VERSION);
        file.i(b == null ? -1 : sosdet.Engine.local());
        file.i(b == null ? 0 : b.length);
        file.bs(b == null ? NOTHING : b);
    }

    @Override
    protected void load(FileGetter file) throws IOException {
        int version = file.i();
        if (version != VERSION) {
            throw new IOException("SOSDET: a section of a city's inputs of version " + version + ", this engine reads " + VERSION);
        }
        boolean readable = file.i() == CityReport.PROTOCOL_VERSION;
        slot = file.i();
        int n = file.i();
        if (n < 0) {
            throw new IOException("SOSDET: a city's inputs of " + n + " bytes");
        }
        state = new byte[n];
        file.bs(state);
        if (!readable) {
            state = NOTHING;
        }
    }

    /** What the city of the human in {@code human} had in flight in the loaded save; null for none. */
    public byte[] of(int human) {
        return human == slot && state.length > 0 ? state : null;
    }
}
