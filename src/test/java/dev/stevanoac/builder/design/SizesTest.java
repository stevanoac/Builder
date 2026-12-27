package dev.stevanoac.builder.design;

import dev.stevanoac.builder.error.TooBigException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class SizesTest {

    @Test
    void findsTheBiggestSizeAsked() {
        assertEquals(200, Sizes.asked("build me a 200x200 castle"));
        assertEquals(200, Sizes.asked("a castle, 50 by 200"));
        assertEquals(120, Sizes.asked("a 20 x 30 x 120 tower"));
        assertEquals(200, Sizes.asked("a wall 200 blocks wide"));
        assertEquals(150, Sizes.asked("a 150-block-tall tower"));
        assertEquals(90, Sizes.asked("a tower with a height of 90"));
        assertEquals(100, Sizes.asked("100 Blocks by 80 blocks arena"));
        assertEquals(1000, Sizes.asked("a 1000 by 1000 city"));
        assertEquals(40, Sizes.asked("shrink it from 100x100 to 40x40"));
        assertEquals(300, Sizes.asked("10x10 windows on a house 300 long"));
    }

    @Test
    void ignoresOtherNumbers() {
        for (String text : new String[]{"a small hut", "a house for 200 villagers", "a castle from the year 1500",
                "use 500 blocks of stone", "a shop called 200", "a mill built in 1850 by 2 brothers", "version 1.200 house", ""}) {
            assertEquals(0, Sizes.asked(text), text);
        }
    }

    @Test
    void checksOnlyFinishedNumbers() throws TooBigException {
        assertEquals(200, assertThrows(TooBigException.class, () -> Sizes.check("{\"size_x\": 200,", 64)).size);
        assertEquals(120, assertThrows(TooBigException.class, () -> Sizes.check("\"size_y\":120,", 64)).size);
        assertEquals(65, assertThrows(TooBigException.class, () -> Sizes.check("\"y2\":64}", 64)).size);
        assertThrows(TooBigException.class, () -> Sizes.check("\"x1\":99999999999,", 64));
        assertDoesNotThrow(() -> Sizes.check("\"size_x\":64,\"size_z\":64,\"x2\":63,\"y1\":0}", 64));
        assertDoesNotThrow(() -> Sizes.check("\"size_x\":200", 64));
        assertDoesNotThrow(() -> Sizes.check("\"name\":\"Tower 200, big\",", 64));
    }
}
