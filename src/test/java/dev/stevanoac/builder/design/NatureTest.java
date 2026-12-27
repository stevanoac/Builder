package dev.stevanoac.builder.design;

import dev.stevanoac.builder.error.BuildException;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import static java.time.Duration.ofSeconds;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTimeout;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NatureTest {

    private static final List<Part.Shape> TREES = List.of(Part.Shape.TREE, Part.Shape.PINE, Part.Shape.PALM);
    private static final List<Part.Shape> ALL = List.of(Part.Shape.TREE, Part.Shape.PINE, Part.Shape.PALM,
            Part.Shape.ROCK, Part.Shape.HILL, Part.Shape.TERRAIN);
    private static final int[][] SIZES = {{1, 1, 1}, {1, 9, 1}, {9, 1, 9}, {2, 2, 2}, {3, 4, 3}, {1, 6, 8}, {12, 2, 12},
            {2, 30, 2}, {30, 3, 5}, {5, 8, 5}, {7, 7, 7}, {9, 18, 9}, {11, 13, 11}, {11, 14, 11}, {16, 10, 14},
            {21, 26, 21}, {31, 9, 31}, {40, 6, 40}, {35, 48, 33}};

    private record Cell(int x, int y, int z) {}

    private static Map<Cell, String> grow(Part.Shape shape, int[] size, long seed, String... blocks) throws BuildException {
        // Corners are unsorted and away from zero on purpose.
        Part part = new Part(shape, Part.Direction.UP, false, 10 + size[0] - 1, 5, 20 + size[2] - 1, 10, 5 + size[1] - 1, 20);
        Map<Cell, String> cells = new LinkedHashMap<>();
        Nature.grow(part, List.of(blocks), new Random(seed), (x, y, z, block) -> {
            Cell cell = new Cell(x - 10, y - 5, z - 20);
            assertTrue(cell.x >= 0 && cell.x < size[0] && cell.y >= 0 && cell.y < size[1] && cell.z >= 0 && cell.z < size[2],
                    shape + " left its box at " + cell);
            assertNull(cells.put(cell, block), shape + " wrote a cell twice: " + cell);
        });
        return cells;
    }

    /** The cells of within that can be walked to from start; corners also steps along edges and corners. */
    private static Set<Cell> reach(Set<Cell> start, Set<Cell> within, boolean corners) {
        Set<Cell> seen = new HashSet<>(start);
        Deque<Cell> open = new ArrayDeque<>(start);
        while (!open.isEmpty()) {
            Cell c = open.pop();
            for (int x = -1; x <= 1; x++) {
                for (int y = -1; y <= 1; y++) {
                    for (int z = -1; z <= 1; z++) {
                        Cell next = new Cell(c.x + x, c.y + y, c.z + z);
                        if ((corners || Math.abs(x) + Math.abs(y) + Math.abs(z) == 1) && within.contains(next) && seen.add(next)) {
                            open.push(next);
                        }
                    }
                }
            }
        }
        return seen;
    }

    @Test
    void staysInsideOnceEachAndRepeatsForTheSameSeed() throws BuildException {
        for (Part.Shape shape : ALL) {
            for (int[] size : SIZES) {
                for (long seed = 0; seed < 4; seed++) {
                    Map<Cell, String> first = grow(shape, size, seed, "oak_log", "oak_leaves", "stone");
                    assertFalse(first.isEmpty(), shape + " built nothing");
                    assertEquals(first, grow(shape, size, seed, "oak_log", "oak_leaves", "stone"), shape.toString());
                }
            }
        }
    }

    @Test
    void seedsGiveDifferentResults() throws BuildException {
        for (Part.Shape shape : ALL) {
            int[] size = {21, 16, 21};
            assertNotEquals(grow(shape, size, 1, "oak_log", "oak_leaves"), grow(shape, size, 2, "oak_log", "oak_leaves"),
                    shape.toString());
        }
    }

    @Test
    void treesHangTogether() throws BuildException {
        for (Part.Shape shape : TREES) {
            for (int[] size : SIZES) {
                for (long seed = 0; seed < 12; seed++) {
                    for (String[] blocks : new String[][]{{"oak_log", "oak_leaves"}, {"oak_log"}}) {
                        Map<Cell, String> cells = grow(shape, size, seed, blocks);
                        Set<Cell> wood = new HashSet<>(), base = new HashSet<>();
                        cells.forEach((cell, block) -> {
                            if (block.startsWith("oak_log")) {
                                wood.add(cell);
                                if (cell.y == 0) {
                                    base.add(cell);
                                }
                            }
                        });
                        String what = shape + " " + size[0] + "x" + size[1] + "x" + size[2] + " seed " + seed;
                        assertTrue(base.contains(new Cell((size[0] - 1) / 2, 0, (size[2] - 1) / 2)), what);
                        assertEquals(wood, reach(base, wood, true), what + " has loose wood");
                        assertEquals(cells.keySet(), reach(wood, cells.keySet(), false), what + " has floating leaves");
                    }
                }
            }
        }
    }

    @Test
    void crownIsThereAndThePineEndsInFoliage() throws BuildException {
        for (Part.Shape shape : TREES) {
            Map<Cell, String> cells = grow(shape, new int[]{13, 18, 13}, 3, "oak_log", "oak_leaves");
            assertTrue(cells.values().stream().filter("oak_leaves"::equals).count() > 60, shape.toString());
        }
        Map<Cell, String> pine = grow(Part.Shape.PINE, new int[]{9, 18, 9}, 3, "oak_log", "oak_leaves");
        assertEquals(List.of(new Cell(4, 17, 4)), pine.keySet().stream().filter(c -> c.y == 17).toList());
        assertEquals("oak_leaves", pine.get(new Cell(4, 17, 4)));
    }

    @Test
    void splitsThePaletteAndOrientsBranches() throws BuildException {
        int[] size = {17, 20, 17};
        Map<Cell, String> tree = grow(Part.Shape.TREE, size, 4, "minecraft:stripped_birch_log", "azalea_leaves", "moss_block");
        assertEquals(Set.of("minecraft:stripped_birch_log", "minecraft:stripped_birch_log[axis=x]",
                        "minecraft:stripped_birch_log[axis=y]", "minecraft:stripped_birch_log[axis=z]", "azalea_leaves", "moss_block"),
                new HashSet<>(tree.values()));
        assertEquals("minecraft:stripped_birch_log", tree.get(new Cell(8, 0, 8)));

        assertEquals("oak_log", grow(Part.Shape.TREE, size, 4, "oak_leaves").get(new Cell(8, 0, 8)));
        assertEquals(Set.of("mushroom_stem", "bamboo_block", "oak_wood[axis=y]"), new HashSet<>(
                grow(Part.Shape.TREE, size, 4, "mushroom_stem", "bamboo_block", "oak_wood[axis=y]").values()));
    }

    @Test
    void withoutFoliageTheTreeIsBareButBranched() throws BuildException {
        for (Part.Shape shape : TREES) {
            Map<Cell, String> cells = grow(shape, new int[]{17, 20, 17}, 5, "oak_log");
            assertTrue(cells.values().stream().allMatch(b -> b.startsWith("oak_log")), shape.toString());
            assertTrue(cells.keySet().stream().anyMatch(c -> Math.abs(c.x - 8) >= 4 || Math.abs(c.z - 8) >= 4), shape.toString());
        }
    }

    @Test
    void rockIsOnePieceWithAWideBase() throws BuildException {
        for (int[] size : SIZES) {
            for (long seed = 0; seed < 8; seed++) {
                Set<Cell> rock = grow(Part.Shape.ROCK, size, seed, "stone", "andesite").keySet();
                assertEquals(rock, reach(Set.of(rock.iterator().next()), rock, false));
                for (Cell c : rock) {
                    assertTrue(c.y != 1 || rock.contains(new Cell(c.x, 0, c.z)), "overhang at " + c);
                }
            }
        }
    }

    @Test
    void groundIsSolidAndLayered() throws BuildException {
        for (Part.Shape shape : List.of(Part.Shape.HILL, Part.Shape.TERRAIN)) {
            int[] size = {31, 12, 29};
            Map<Cell, String> cells = grow(shape, size, 6, "grass_block", "dirt", "stone");
            Map<Cell, String> twoBlocks = grow(shape, size, 6, "sand", "sandstone");
            cells.forEach((cell, block) -> {
                int depth = 0;
                while (cells.containsKey(new Cell(cell.x, cell.y + depth + 1, cell.z))) {
                    depth++;
                }
                assertEquals(depth == 0 ? "grass_block" : depth <= 3 ? "dirt" : "stone", block);
                assertEquals(depth == 0 ? "sand" : "sandstone", twoBlocks.get(cell));
                assertTrue(cell.y == 0 || cells.containsKey(new Cell(cell.x, cell.y - 1, cell.z)), "gap under " + cell);
            });
        }
    }

    @Test
    void hillRisesInTheMiddleAndLeavesTheCornersEmpty() throws BuildException {
        for (long seed = 0; seed < 8; seed++) {
            Set<Cell> hill = grow(Part.Shape.HILL, new int[]{31, 9, 31}, seed, "stone").keySet();
            assertTrue(hill.stream().anyMatch(c -> c.y >= 7 && Math.abs(c.x - 15) < 8 && Math.abs(c.z - 15) < 8));
            assertTrue(hill.stream().noneMatch(c -> (c.x < 3 || c.x > 27) && (c.z < 3 || c.z > 27)));
        }
    }

    @Test
    void terrainCoversEverythingRollingGently() throws BuildException {
        for (long seed = 0; seed < 8; seed++) {
            for (int[] size : new int[][]{{40, 6, 40}, {64, 16, 24}, {25, 4, 25}}) {
                int[][] top = new int[size[0]][size[2]];
                Set<Cell> cells = grow(Part.Shape.TERRAIN, size, seed, "stone").keySet();
                cells.forEach(c -> top[c.x][c.z] = Math.max(top[c.x][c.z], c.y));
                int low = size[1], high = 0;
                for (int x = 0; x < size[0]; x++) {
                    for (int z = 0; z < size[2]; z++) {
                        assertTrue(cells.contains(new Cell(x, 0, z)));
                        assertTrue(x == 0 || Math.abs(top[x][z] - top[x - 1][z]) <= 1);
                        assertTrue(z == 0 || Math.abs(top[x][z] - top[x][z - 1]) <= 1);
                        low = Math.min(low, top[x][z]);
                        high = Math.max(high, top[x][z]);
                    }
                }
                assertTrue(high - low >= (size[1] - 1) / 2, "too flat: " + low + " to " + high);
            }
        }
    }

    @Test
    void hugeTerrainIsQuick() {
        Part part = new Part(Part.Shape.TERRAIN, Part.Direction.UP, false, 0, 0, 0, 255, 63, 255);
        assertTimeout(ofSeconds(10), () -> Nature.grow(part, List.of("grass_block", "dirt", "stone"), new Random(1),
                (x, y, z, block) -> {}));
    }
}
