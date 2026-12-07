package sosdet.game.cmd;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import org.junit.jupiter.api.Test;

/** Only a tool a debug panel armed places as a debug command (plan 0024): never a placer matched by identity alone. */
class DebugArmingTest {

    private final Object entry = new Object();
    private final Object placer = new Object();
    private final Object undo = new Object();
    private final Object second = new Object();
    private final Object panelTool = new Object();
    private final Object landingTool = new Object();

    private DebugArming armed() {
        DebugArming a = new DebugArming();
        a.begin(entry, placer, undo, second);
        a.activated(panelTool, placer);
        a.end();
        return a;
    }

    /**
     * The city panel's landing party is the landing view's own placer: the landing view's tool, armed without the panel,
     * places as vanilla, and so does the panel's own tool once something else arms it.
     */
    @Test
    void theLandingViewsToolIsNeverADebugTool() {
        DebugArming a = armed();
        assertEquals(DebugArming.PLACER, a.which(panelTool, placer));
        a.activated(landingTool, placer); // the landing view arms the same placer in its own tool manager
        assertEquals(DebugArming.NONE, a.which(landingTool, placer));
        assertNull(a.entry(landingTool));
        a.activated(panelTool, placer); // the same tool armed again with it, not from the panel
        assertEquals(DebugArming.NONE, a.which(panelTool, placer));
        assertEquals(DebugArming.NONE, new DebugArming().which(panelTool, placer), "nothing armed, nothing matches");
    }

    @Test
    void theArmedToolKeepsItsEntryThroughTheUndoAndTheSecondClickAndBack() {
        DebugArming a = armed();
        a.activated(panelTool, undo);
        assertEquals(DebugArming.UNDO, a.which(panelTool, undo));
        a.activated(panelTool, placer); // the undo button again: back to the placer
        assertEquals(DebugArming.PLACER, a.which(panelTool, placer));
        assertSame(entry, a.entry(panelTool));
        a.activated(panelTool, second); // a two-click placer arms its second tool
        assertEquals(DebugArming.SECOND, a.which(panelTool, second));
        a.activated(panelTool, new Object()); // anything else ends it
        assertEquals(DebugArming.NONE, a.which(panelTool, placer));
        assertNull(a.entry(panelTool));
    }

    @Test
    void anUndoOfAnotherKindOfToolJoinsItsEntryAndANewGameForgetsEverything() {
        DebugArming a = armed();
        Object undoTool = new Object();
        a.activated(undoTool, undo); // the undo is another kind of placer: the ToolPlacer swaps to another tool
        assertEquals(DebugArming.UNDO, a.which(undoTool, undo));
        a.activated(panelTool, placer); // and back
        assertEquals(DebugArming.PLACER, a.which(panelTool, placer));
        a.activated(undoTool, new Object()); // the undo tool takes something else up: it leaves the entry
        assertEquals(DebugArming.NONE, a.which(undoTool, undo));
        a.clear();
        assertEquals(DebugArming.NONE, a.which(panelTool, placer));
    }
}
