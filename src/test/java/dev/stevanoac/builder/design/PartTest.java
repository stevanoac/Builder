package dev.stevanoac.builder.design;

import dev.stevanoac.builder.error.BuildException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static dev.stevanoac.builder.design.Part.Direction.EAST;
import static dev.stevanoac.builder.design.Part.Direction.UP;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PartTest {

    private static Set<List<Integer>> cells(Part.Shape shape, Part.Direction direction, boolean hollow, int... c) throws BuildException {
        Set<List<Integer>> cells = new HashSet<>();
        new Part(shape, direction, hollow, c[0], c[1], c[2], c[3], c[4], c[5])
                .forEachCell((x, y, z) -> assertTrue(cells.add(List.of(x, y, z))));
        return cells;
    }

    /** Layers from y=0 up, rows from z=0, '#' filled: "row,row/row,row". */
    private static Set<List<Integer>> drawn(String picture) {
        Set<List<Integer>> cells = new HashSet<>();
        String[] layers = picture.split("/");
        for (int y = 0; y < layers.length; y++) {
            String[] rows = layers[y].split(",");
            for (int z = 0; z < rows.length; z++) {
                for (int x = 0; x < rows[z].length(); x++) {
                    if (rows[z].charAt(x) == '#') {
                        cells.add(List.of(x, y, z));
                    }
                }
            }
        }
        return cells;
    }

    private static List<Integer> layerSizes(Set<List<Integer>> cells, int axis, int count) {
        return IntStream.range(0, count)
                .mapToObj(i -> (int) cells.stream().filter(cell -> cell.get(axis) == i).count())
                .collect(Collectors.toList());
    }

    @Test
    void smallSpheres() throws BuildException {
        assertEquals(drawn(".#.,###,.#./###,###,###/.#.,###,.#."), cells(Part.Shape.SPHERE, UP, false, 0, 0, 0, 2, 2, 2));
        Set<List<Integer>> sphere = cells(Part.Shape.SPHERE, UP, false, 4, 4, 4, 0, 0, 0);
        for (List<Integer> c : sphere) {
            int x = c.get(0), y = c.get(1), z = c.get(2);
            assertTrue(sphere.containsAll(List.of(List.of(4 - x, y, z), List.of(x, 4 - y, z), List.of(z, x, y))));
        }
        assertFalse(sphere.contains(List.of(0, 0, 0)));
    }

    @Test
    void pyramidHasFullStepsAndOneTip() throws BuildException {
        Set<List<Integer>> pyramid = cells(Part.Shape.PYRAMID, UP, false, 0, 0, 0, 6, 3, 6);
        assertEquals(List.of(49, 25, 9, 1), layerSizes(pyramid, 1, 4));
        assertTrue(pyramid.contains(List.of(3, 3, 3)));
    }

    @Test
    void evenSizesKeepTheirTip() throws BuildException {
        for (Part.Shape shape : List.of(Part.Shape.CONE, Part.Shape.PYRAMID)) {
            List<Integer> layers = layerSizes(cells(shape, UP, false, 0, 0, 0, 5, 5, 5), 1, 6);
            assertEquals(4, layers.get(5), shape.name());
        }
        assertEquals(List.of(12, 4), layerSizes(cells(Part.Shape.CONE, UP, false, 0, 0, 0, 3, 1, 3), 1, 2));
    }

    @ParameterizedTest
    @CsvSource({"UP,1", "DOWN,1", "NORTH,2", "SOUTH,2", "EAST,0", "WEST,0"})
    void cylinderFollowsItsAxis(Part.Direction direction, int axis) throws BuildException {
        int[] far = {2, 2, 2};
        far[axis] = 3;
        Set<List<Integer>> cylinder = cells(Part.Shape.CYLINDER, direction, false, 0, 0, 0, far[0], far[1], far[2]);
        // A 3-wide circle is the full square, so shrink to 5 wide to see the rounding.
        assertEquals(36, cylinder.size());
        int[] wide = {4, 4, 4};
        wide[axis] = 1;
        assertEquals(List.of(21, 21), layerSizes(cells(Part.Shape.CYLINDER, direction, false, 0, 0, 0, wide[0], wide[1], wide[2]), axis, 2));
    }

    @Test
    void domeBulgesTowardItsDirection() throws BuildException {
        Set<List<Integer>> up = cells(Part.Shape.DOME, UP, false, 0, 0, 0, 6, 3, 6);
        Set<List<Integer>> down = cells(Part.Shape.DOME, Part.Direction.DOWN, false, 0, 0, 0, 6, 3, 6);
        List<Integer> layers = layerSizes(up, 1, 4);
        assertEquals(layers.reversed(), layerSizes(down, 1, 4));
        assertTrue(layers.get(0) > layers.get(3));
        assertEquals(drawn(".###.,#####,#####,#####,.###./.....,.###.,.###.,.###.,....."),
                cells(Part.Shape.DOME, UP, false, 0, 0, 0, 4, 1, 4));
    }

    @ParameterizedTest
    @CsvSource({"EAST,0,true", "WEST,0,false", "SOUTH,2,true", "NORTH,2,false"})
    void rampRisesTowardItsDirection(Part.Direction direction, int axis, boolean positive) throws BuildException {
        int[] far = {1, 2, 1};
        far[axis] = 2;
        List<Integer> expected = List.of(2, 4, 6);
        assertEquals(positive ? expected : expected.reversed(),
                layerSizes(cells(Part.Shape.RAMP, direction, false, 0, 0, 0, far[0], far[1], far[2]), axis, 3));
    }

    @ParameterizedTest
    @CsvSource({
            // 4 long, 2 high: shallow. 2 long, 5 high: steep.
            "3,1,false,'####/..##'",
            "3,1,true,'##../..##'",
            "1,4,false,'##/##/##/.#/.#'",
            "1,4,true,'#./#./#./.#/.#'",
    })
    void rampSlopes(int x, int y, boolean hollow, String layers) throws BuildException {
        assertEquals(drawn(layers), cells(Part.Shape.RAMP, EAST, hollow, 0, 0, 0, x, y, 0));
    }

    @Test
    void lines() throws BuildException {
        Set<List<Integer>> diagonal = Set.of(List.of(0, 0, 0), List.of(1, 1, 1), List.of(2, 2, 2));
        assertEquals(diagonal, cells(Part.Shape.LINE, UP, true, 0, 0, 0, 2, 2, 2));
        assertEquals(diagonal, cells(Part.Shape.LINE, UP, false, 2, 2, 2, 0, 0, 0));
        assertEquals(Set.of(List.of(0, 2, 0), List.of(1, 2, 0), List.of(2, 1, 0), List.of(3, 1, 0), List.of(4, 0, 0)),
                cells(Part.Shape.LINE, UP, false, 0, 2, 0, 4, 0, 0));
        assertEquals(Set.of(List.of(1, 1, 1)), cells(Part.Shape.LINE, UP, false, 1, 1, 1, 1, 1, 1));
    }

    @Test
    void hollowBoxKeepsItsShell() throws BuildException {
        assertEquals(26, cells(Part.Shape.BOX, UP, true, 0, 0, 0, 2, 2, 2).size());
        assertEquals(1, cells(Part.Shape.BOX, UP, true, 0, 0, 0, 0, 0, 0).size());
    }

    @ParameterizedTest
    @EnumSource(value = Part.Shape.class, names = {"BOX", "SPHERE", "DOME", "CYLINDER", "CONE", "PYRAMID"})
    void hollowShapesHaveNoGaps(Part.Shape shape) throws BuildException {
        for (int size : new int[]{8, 9}) {
            int far = size - 1;
            Set<List<Integer>> solid = cells(shape, UP, false, 0, 0, 0, far, far, far);
            Set<List<Integer>> shell = cells(shape, UP, true, 0, 0, 0, far, far, far);
            assertTrue(solid.containsAll(shell));
            Set<List<Integer>> reached = new HashSet<>();
            ArrayDeque<List<Integer>> queue = new ArrayDeque<>(List.of(List.of(-1, -1, -1)));
            while (!queue.isEmpty()) {
                List<Integer> from = queue.poll();
                for (int i = 0; i < 6; i++) {
                    Integer[] next = from.toArray(Integer[]::new);
                    next[i / 2] += i % 2 * 2 - 1;
                    List<Integer> to = Arrays.asList(next);
                    if (Arrays.stream(next).allMatch(n -> n >= -1 && n <= size) && !shell.contains(to) && reached.add(to)) {
                        queue.add(to);
                    }
                }
            }
            Set<List<Integer>> inside = new HashSet<>(solid);
            inside.removeAll(shell);
            assertFalse(inside.isEmpty());
            assertTrue(inside.stream().noneMatch(reached::contains));
        }
    }

    @ParameterizedTest
    @EnumSource(value = Part.Shape.class, names = {"TREE", "PINE", "PALM", "ROCK", "HILL", "TERRAIN", "OBJECT"})
    void generatedAndCopiedShapesHaveNoCellsOfTheirOwn(Part.Shape shape) {
        assertThrows(IllegalStateException.class, () -> cells(shape, UP, false, 0, 0, 0, 2, 2, 2));
    }
}
