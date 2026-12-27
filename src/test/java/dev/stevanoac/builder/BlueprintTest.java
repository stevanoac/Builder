package dev.stevanoac.builder;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BlueprintTest {

    private static String design(String... parts) {
        return "{\"name\":\"Test\",\"size_x\":8,\"size_z\":6,\"parts\":[" + String.join(",", parts) + "]}";
    }

    private static Blueprint parse(String... parts) throws BuildException {
        return Blueprint.parse(design(parts), 10, 200, block -> !block.equals("not_a_block"));
    }

    private static String part(String shape, String corners, String mirror, String... blocks) {
        String[] c = corners.split(",");
        return ("{\"shape\":\"%s\",\"x1\":%s,\"y1\":%s,\"z1\":%s,\"x2\":%s,\"y2\":%s,\"z2\":%s,"
                + "\"direction\":\"up\",\"hollow\":false,\"mirror\":\"%s\",\"blocks\":[\"%s\"]}")
                .formatted(shape, c[0], c[1], c[2], c[3], c[4], c[5], mirror, String.join("\",\"", blocks));
    }

    private static String box(String corners, String block) {
        return part("box", corners, "none", block);
    }

    private static Blueprint.Voxel voxel(int x, int y, int z, String block, boolean flipX, boolean flipZ) {
        return new Blueprint.Voxel(x, y, z, block, flipX, flipZ);
    }

    @Test
    void laterPartsOverwriteAndMoveToTheEnd() throws BuildException {
        Blueprint blueprint = parse(box("2,0,0,0,0,0", " Stone "), box("1,0,0,1,0,0", "air"));
        assertEquals("Test", blueprint.name());
        assertEquals(2, blueprint.parts());
        assertEquals(List.of(
                voxel(0, 0, 0, "stone", false, false),
                voxel(2, 0, 0, "stone", false, false),
                voxel(1, 0, 0, "air", false, false)), blueprint.voxels());
    }

    @Test
    void mirrorsAcrossTheMiddle() throws BuildException {
        assertEquals(List.of(voxel(1, 0, 2, "stone", false, false), voxel(6, 0, 2, "stone", true, false)),
                parse(part("box", "1,0,2,1,0,2", "x", "stone")).voxels());
        assertEquals(List.of(voxel(1, 0, 2, "stone", false, false), voxel(1, 0, 3, "stone", false, true)),
                parse(part("box", "1,0,2,1,0,2", "z", "stone")).voxels());
        assertEquals(List.of(
                        voxel(1, 0, 2, "stone", false, false), voxel(6, 0, 2, "stone", true, false),
                        voxel(1, 0, 3, "stone", false, true), voxel(6, 0, 3, "stone", true, true)),
                parse(part("box", "1,0,2,1,0,2", "both", "stone")).voxels());
    }

    @Test
    void originalWinsWhereCopiesOverlap() throws BuildException {
        List<Blueprint.Voxel> voxels = parse(part("box", "0,0,0,7,0,0", "x", "stone")).voxels();
        assertEquals(8, voxels.size());
        assertTrue(voxels.stream().noneMatch(Blueprint.Voxel::flipX));
    }

    @Test
    void mixesBlocksTheSameWayEveryTimeAndCopiesThePicks() throws BuildException {
        String mixed = part("box", "0,0,0,3,4,4", "x", "stone", "stone", "cobblestone");
        List<Blueprint.Voxel> voxels = parse(mixed).voxels();
        assertEquals(voxels, parse(mixed).voxels());
        assertEquals(2, voxels.stream().map(Blueprint.Voxel::block).distinct().count());
        for (int i = 0; i < 100; i++) {
            assertEquals(voxels.get(i).block(), voxels.get(i + 100).block());
            assertEquals(7 - voxels.get(i).x(), voxels.get(i + 100).x());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"lava", "minecraft:lava[level=0]", "TNT", "repeating_command_block", "fire", "nether_portal", "not_a_block"})
    void rejectsDangerousAndUnknownBlocks(String block) {
        assertThrows(BuildException.class, () -> parse(box("0,0,0,0,0,0", block)));
        // Listed but possibly never picked still counts.
        assertThrows(BuildException.class, () -> parse(part("box", "0,0,0,0,0,0", "none", "stone", block)));
    }

    @Test
    void allowsHarmlessBlocksWithSimilarNames() throws BuildException {
        parse(box("0,0,0,0,0,0", "campfire[lit=true]"));
    }

    @ParameterizedTest
    @CsvSource({
            "'0,0,0,10,0,0',none", "'-1,0,0,0,0,0',none", "'0,10,0,0,0,0',none", "'8,0,0,8,0,0',x", "'0,0,6,0,0,6',both",
            "'0,0,0,2000000000,0,0',none", "'-2000000000,0,0,2000000000,0,0',none",
    })
    void rejectsPartsOutsideTheBuild(String corners, String mirror) {
        for (String shape : List.of("box", "line")) {
            BuildException e = assertThrows(BuildException.class, () -> parse(part(shape, corners, mirror, "stone")));
            assertTrue(e.getMessage().contains(mirror.equals("none") ? "bigger than 10" : "mirrored"), e.getMessage());
        }
    }

    @Test
    void limitsBlocksCountingCopiesAndOverlaps() throws BuildException {
        parse(box("0,0,0,9,1,9", "stone"));
        parse(part("box", "0,0,0,3,4,4", "x", "stone"));
        for (String[] parts : List.of(
                new String[]{box("0,0,0,9,1,9", "stone"), box("0,0,0,0,0,0", "stone")},
                new String[]{part("box", "0,0,0,7,2,4", "x", "stone"), box("0,0,0,0,0,0", "stone")},
                new String[]{box("0,0,0,9,9,9", "stone")})) {
            BuildException e = assertThrows(BuildException.class, () -> parse(parts));
            assertTrue(e.getMessage().contains("more than 200 blocks"), e.getMessage());
        }
    }

    @Test
    void limitsCellsScanned() {
        String big = "{\"name\":\"x\",\"size_x\":400,\"size_z\":400,\"parts\":[" + box("0,0,0,399,399,399", "stone") + "]}";
        BuildException e = assertThrows(BuildException.class, () -> Blueprint.parse(big, 400, 100, block -> true));
        assertTrue(e.getMessage().contains("too complicated"), e.getMessage());
    }

    @Test
    void rejectsBadFields() {
        String good = design(box("0,0,0,0,0,0", "stone"));
        List<String> bad = new ArrayList<>(List.of(
                "", "null", "[]", "{}", good.substring(0, good.length() - 5),
                "{\"name\":\"x\",\"size_x\":8,\"size_z\":6,\"parts\":[{}]}"));
        for (String[] change : new String[][]{
                {"\"size_x\":8", "\"size_x\":0"}, {"\"size_x\":8", "\"size_x\":8.5"}, {"\"size_z\":6,", ""},
                {"\"x2\":0", "\"x2\":1.5"}, {"\"x2\":0", "\"x2\":99999999999"}, {"\"x2\":0", "\"x2\":\"0\""},
                {"\"box\"", "\"torus\""}, {"\"up\"", "\"left\""}, {"\"none\"", "\"y\""}, {"false", "\"no\""},
                {"[\"stone\"]", "[]"}, {"[\"stone\"]", "[null]"}, {"[\"stone\"]", "\"stone\""}, {"\"box\"", "\"ramp\""}}) {
            bad.add(good.replace(change[0], change[1]));
        }
        for (String json : bad) {
            BuildException e = assertThrows(BuildException.class, () -> Blueprint.parse(json, 10, 200, block -> true), json);
            assertTrue(e.getMessage().contains("wasn't a complete design"), json);
        }
    }

    @Test
    void rejectsEmptyAndOversizedDesigns() {
        BuildException empty = assertThrows(BuildException.class, () -> parse());
        assertTrue(empty.getMessage().contains("was empty"));
        String wide = design(box("0,0,0,0,0,0", "stone")).replace("\"size_x\":8", "\"size_x\":11");
        BuildException big = assertThrows(BuildException.class, () -> Blueprint.parse(wide, 10, 200, block -> true));
        assertTrue(big.getMessage().contains("bigger than"));
    }
}
