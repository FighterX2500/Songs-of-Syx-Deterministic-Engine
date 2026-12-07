package sosdet.ext;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import snake2d.util.file.FileGetter;
import snake2d.util.file.FilePutter;

/** A mod's section in the game's save format, through the engine's frame (engine ADR 0006). */
class SectionFrameTest {

    @TempDir
    Path dir;

    /** Writes the section framed, as the game's save does, and returns a reader of the file. */
    private FileGetter saved(String key, ModSection s, int extraInts) throws IOException {
        Path file = dir.resolve(key + ".bin");
        FilePutter p = new FilePutter(file, 1 << 12);
        SectionFrame.save(key, s, p);
        for (int i = 0; i < extraInts; i++) {
            p.i(i);
        }
        p.save();
        return new FileGetter(file);
    }

    @Test
    void aSectionSavedAndLoadedHoldsTheSameStateAndHash() throws IOException {
        ModRegistryTest.Counter a = new ModRegistryTest.Counter();
        a.value = 1L << 50;
        FileGetter f = saved("mymod.state", a, 0);
        ModRegistryTest.Counter b = new ModRegistryTest.Counter();
        SectionFrame.load("mymod.state", b, f);
        assertEquals(a.value, b.value);
        assertEquals(a.hash(17), b.hash(17));
        assertNotEquals(a.hash(17), new ModRegistryTest.Counter().hash(17), "the hash sees the state");
    }

    @Test
    void aSaveWithoutTheSectionLeavesItAsResetMade() {
        ModRegistry m = new ModRegistry();
        ModRegistryTest.Counter c = new ModRegistryTest.Counter();
        c.value = 99; // what an earlier game left in the mod's object
        m.section("mymod.state", c);
        m.close();
        m.resetSections(); // a new game or a load: the save then holds no section, so nothing loads
        assertEquals(0, c.value);
        assertEquals(1, c.resets);
        assertEquals(1, m.sections());
        assertEquals("mymod.state", m.sectionKey(0));
    }

    @Test
    void aSectionThatReadsLessThanItWroteFailsNamingItsKey() throws IOException {
        ModSection writesTwo = new ModRegistryTest.Counter() {
            @Override
            public void save(FilePutter file) {
                super.save(file);
                file.i(5);
            }
        };
        FileGetter f = saved("mymod.state", writesTwo, 1);
        IOException e = assertThrows(IOException.class,
                () -> SectionFrame.load("mymod.state", new ModRegistryTest.Counter(), f));
        assertEquals(true, e.getMessage().contains("mymod.state"));
    }

    @Test
    void anotherFrameFormatIsRefused() throws IOException {
        Path file = dir.resolve("other.bin");
        FilePutter p = new FilePutter(file, 64);
        p.i(SectionFrame.FORMAT + 1);
        p.i(0);
        p.save();
        assertThrows(IOException.class, () -> SectionFrame.load("mymod.state", new ModRegistryTest.Counter(),
                new FileGetter(file)));
        Files.delete(file);
    }

    @Test
    void sectionsHashInKeyOrderWhateverTheRegistrationOrder() {
        ModRegistry one = new ModRegistry();
        ModRegistry two = new ModRegistry();
        ModRegistryTest.Counter a1 = counter(1);
        ModRegistryTest.Counter b1 = counter(2);
        one.section("mymod.a", a1);
        one.section("mymod.b", b1);
        two.section("mymod.b", counter(2));
        two.section("mymod.a", counter(1));
        one.close();
        two.close();
        assertEquals(one.hashSections(5), two.hashSections(5));
        assertEquals(5, new ModRegistry().hashSections(5), "no section: the hash as before");
        assertEquals(true, one.worldKey("mymod.a"));
        assertEquals(false, one.worldKey(ModRegistry.APPLIED_KEY), "no crossing: no totals section");
    }

    private static ModRegistryTest.Counter counter(long v) {
        ModRegistryTest.Counter c = new ModRegistryTest.Counter();
        c.value = v;
        return c;
    }
}
