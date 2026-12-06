package sosdet.game.cmd;

/**
 * A session's developer debug panels (plan 0024): whether developer tools are on (the mod's test switch).
 */
public final class DebugPanels {

    private boolean devTools;

    public boolean devTools() {
        return devTools;
    }

    public void devTools(boolean on) {
        devTools = on;
    }
}
