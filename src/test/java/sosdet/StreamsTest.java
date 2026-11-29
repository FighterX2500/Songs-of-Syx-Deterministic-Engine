package sosdet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

class StreamsTest {

    private final Random simulation = new Random(1);
    private final Streams streams = new Streams();

    @Test
    void outsideTheStepEveryDrawIsCosmetic() {
        assertNotSame(simulation, streams.pick(simulation));
        assertEquals(0, streams.simulationDraws());
    }

    @Test
    void insideTheStepTheSimulationThreadDrawsFromTheSimulation() {
        streams.enter();
        assertSame(simulation, streams.pick(simulation));
        assertEquals(1, streams.simulationDraws());
        streams.leave();
        assertNotSame(simulation, streams.pick(simulation));
    }

    @Test
    void anotherThreadDuringTheStepDrawsCosmeticAndIsCounted() throws InterruptedException {
        streams.enter();
        AtomicReference<Random> got = new AtomicReference<>();
        Thread render = new Thread(() -> got.set(streams.pick(simulation)));
        render.start();
        render.join();
        assertNotSame(simulation, got.get());
        assertEquals(1, streams.foreignDraws());
        assertEquals(0, streams.simulationDraws());
    }

    @Test
    void visualCodeInsideTheStepDrawsCosmetic() {
        streams.enter();
        streams.cosmeticBegin();
        assertNotSame(simulation, streams.pick(simulation));
        streams.cosmeticEnd();
        assertSame(simulation, streams.pick(simulation));
        assertThrows(IllegalStateException.class, streams::cosmeticEnd);
    }

    /**
     * A resync loads on PCs that stand at different steps (in the rig the host saves at 3000 while its peers have run
     * to 3040). A step that drew nothing after its last reseed left that reseed waiting, so the load's first draw took
     * the step's seed instead of the load's, and the game the load built (the lightning's timers, a stage's acts, the
     * traits' totals) came out differently on each PC. Seeded by hand, the load draws from the load's seed alone.
     */
    @Test
    void aLoadSeededByHandIgnoresAReseedTheLastStepLeftWaiting() {
        Random a = new Random(1);
        Random b = new Random(2);
        Streams pcA = new Streams();
        Streams pcB = new Streams();
        pcA.reseed(3000); // each PC's last step reseeded and drew nothing after
        pcB.reseed(3040);
        a.setSeed(99); // the load's seed, as RND.setSeed does
        b.setSeed(99);
        pcA.seeded();
        pcB.seeded();
        pcA.enter();
        pcB.enter();
        int expected = new Random(99).nextInt();
        assertEquals(expected, pcA.pick(a).nextInt());
        assertEquals(expected, pcB.pick(b).nextInt());
    }

    /**
     * SOS-223: a message's window is built only on the PC whose player the message is for (SOS-89). A random text
     * picked while it was built was a world draw there alone, so the clock split by one draw (248018 against 248017
     * in the 2026-11-17 playtest, after an NPC's help against raiders). Built inside cosmetic, every PC counts alike
     * and the step's next draw matches.
     */
    @Test
    void aMessageWindowBuiltOnOnePcOnlyDrawsNothingFromTheWorld() {
        Random simA = new Random(7);
        Random simB = new Random(7);
        Streams a = new Streams();
        Streams b = new Streams();
        a.enter();
        a.worldPart(true);
        b.enter();
        b.worldPart(true);
        a.pick(simA).nextFloat(); // the fight's own draw, on both
        b.pick(simB).nextFloat();
        a.pick(simA).nextInt(3); // the window's text, on A only, as before the fix
        assertEquals(b.worldDraws() + 1, a.worldDraws());

        Random simC = new Random(7);
        Random simD = new Random(7);
        Streams c = new Streams();
        Streams d = new Streams();
        c.enter();
        c.worldPart(true);
        d.enter();
        d.worldPart(true);
        c.pick(simC).nextFloat();
        d.pick(simD).nextFloat();
        c.cosmeticBegin(); // Message.send around Messages.add (patch 16)
        c.pick(simC).nextInt(3);
        c.cosmeticEnd();
        assertEquals(d.worldDraws(), c.worldDraws());
        assertEquals(d.pick(simD).nextInt(), c.pick(simC).nextInt());
    }

    @Test
    void aJobHandedToAnotherThreadDrawsFromTheSimulationUntilGivenBack() throws InterruptedException {
        streams.enter();
        assertTrue(streams.isSimulationThread());
        AtomicReference<Random> during = new AtomicReference<>();
        Thread gl = new Thread(() -> {
            Thread previous = streams.lend();
            during.set(streams.pick(simulation));
            streams.giveBack(previous);
        });
        gl.start();
        gl.join();
        assertSame(simulation, during.get());
        assertTrue(streams.isSimulationThread());
        streams.leave();
        assertFalse(streams.isSimulationThread());
    }
}
