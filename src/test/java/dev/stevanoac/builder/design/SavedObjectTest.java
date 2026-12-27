package dev.stevanoac.builder.design;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SavedObjectTest {

    @Test
    void summaryNamesTheMainBlocksIgnoringStates() {
        SavedObject tree = new SavedObject(3, 5, 3, List.of(
                new SavedObject.Cell(1, 0, 1, "minecraft:birch_log[axis=y]"),
                new SavedObject.Cell(0, 1, 1, "minecraft:birch_leaves[distance=1,persistent=false]"),
                new SavedObject.Cell(1, 1, 1, "minecraft:birch_leaves[distance=2,persistent=false]"),
                new SavedObject.Cell(2, 1, 1, "birch_leaves")));

        assertEquals("3x5x3, 75% birch_leaves, 25% birch_log", tree.summary());
    }

    @Test
    void describingKeepsTheObjectAndItsSummary() {
        SavedObject rock = new SavedObject(1, 1, 1, List.of(new SavedObject.Cell(0, 0, 0, "stone")));
        SavedObject described = rock.describedAs("A rock");

        assertEquals("", rock.description());
        assertEquals("A rock", described.description());
        assertEquals(rock.cells(), described.cells());
        assertEquals(rock.summary(), described.summary());
    }
}
