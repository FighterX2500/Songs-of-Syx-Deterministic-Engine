package sosdet.game;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

import init.constant.C;
import view.main.VIEW;
import view.tool.ToolManager;
import view.tool.ToolPlacer;

/**
 * Test tooling ({@code Engine.toolClickAt}, plan 0024): the armed placement tool's click, as if the mouse were on a
 * tile, through the tool's own click from the hooks on. The point tools' clicks take their point through
 * {@code sosdetClickAt} (patch 93); the area tool's drag has none and isn't clicked. The tool, the managers' current tool
 * and the placer's current tool are package-private or private: reflected once.
 */
public final class ToolClicks {

    private static final String VERSION = " (SOSDET supports Songs of Syx V71, build 71.44)";
    private static final Field MANAGER_CURRENT = field(ToolManager.class, "current");
    private static final Field PLACER_CURRENT = field(ToolPlacer.class, "current");
    /** The point tools, and whether each takes a pixel (the simple tool) or a tile. */
    private static final String[] TOOLS = {"view.tool.PlacableFixedTool", "view.tool.PlacableSingleTool",
        "view.tool.PlacableSimpleTileTool", "view.tool.PlacableSimpleTool"};
    private static final boolean[] PIXEL = {false, false, false, true};
    private static final Class<?>[] TOOL_CLASSES = new Class<?>[TOOLS.length];
    private static final Method[] CLICK_AT = new Method[TOOLS.length];

    static {
        for (int i = 0; i < TOOLS.length; i++) {
            try {
                TOOL_CLASSES[i] = Class.forName(TOOLS[i], false, ToolClicks.class.getClassLoader());
                CLICK_AT[i] = TOOL_CLASSES[i].getDeclaredMethod("sosdetClickAt", int.class, int.class);
                CLICK_AT[i].setAccessible(true);
            } catch (ClassNotFoundException | NoSuchMethodException e) {
                throw new IllegalStateException("SOSDET: no " + TOOLS[i] + ".sosdetClickAt" + VERSION, e);
            }
        }
    }

    private ToolClicks() {
    }

    /**
     * Clicks the placement tool armed in the active view's tool manager, or else the other view's, at tile
     * {@code tx, ty}; false when neither holds a point tool.
     */
    public static boolean clickAt(int tx, int ty) {
        ToolManager city = VIEW.s().tools;
        ToolManager world = VIEW.world().tools;
        boolean cityFirst = !VIEW.world().isActive();
        return click(cityFirst ? city : world, tx, ty) || click(cityFirst ? world : city, tx, ty);
    }

    private static boolean click(ToolManager m, int tx, int ty) {
        try {
            if (MANAGER_CURRENT.get(m) != m.placer) {
                return false;
            }
            Object tool = PLACER_CURRENT.get(m.placer);
            for (int i = 0; tool != null && i < TOOLS.length; i++) {
                if (TOOL_CLASSES[i] == tool.getClass()) {
                    int x = PIXEL[i] ? tx * C.TILE_SIZE + C.TILE_SIZEH : tx;
                    int y = PIXEL[i] ? ty * C.TILE_SIZE + C.TILE_SIZEH : ty;
                    CLICK_AT[i].invoke(tool, x, y);
                    return true;
                }
            }
            return false;
        } catch (IllegalAccessException | InvocationTargetException e) {
            throw new IllegalStateException("SOSDET: cannot click the armed tool" + VERSION, e);
        }
    }

    private static Field field(Class<?> c, String name) {
        try {
            Field f = c.getDeclaredField(name);
            f.setAccessible(true);
            return f;
        } catch (NoSuchFieldException e) {
            throw new IllegalStateException("SOSDET: no field " + c.getName() + "." + name + VERSION, e);
        }
    }
}
