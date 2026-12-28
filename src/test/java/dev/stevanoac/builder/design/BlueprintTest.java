package dev.stevanoac.builder.design;

import dev.stevanoac.builder.error.BuildException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BlueprintTest {

    private static String design(String... parts) {
        return "{\"name\":\"Test\",\"size_x\":8,\"size_z\":6,\"parts\":[" + String.join(",", parts) + "]}";
    }

    private static Blueprint parse(String... parts) throws BuildException {
        return Blueprint.parse(design(parts), 10, 200, Map.of(), names(block -> !block.equals("not_a_block")));
    }

    private static BlockNames names(Predicate<String> isRealBlock) {
        return new BlockNames(List.of("stone", "stone_bricks", "oak_stairs", "oak_planks", "oak_log", "oak_leaves", "dirt"), isRealBlock);
    }

    private static String part(String shape, String corners, String copies, String... blocks) {
        String[] c = corners.split(",");
        return ("{\"shape\":\"%s\",\"x1\":%s,\"y1\":%s,\"z1\":%s,\"x2\":%s,\"y2\":%s,\"z2\":%s,"
                + "\"direction\":\"up\",\"hollow\":false,\"copies\":\"%s\",\"blocks\":[\"%s\"]}")
                .formatted(shape, c[0], c[1], c[2], c[3], c[4], c[5], copies, String.join("\",\"", blocks));
    }

    private static String box(String corners, String block) {
        return part("box", corners, "none", block);
    }

    private static Blueprint.Voxel voxel(int x, int y, int z, String block, boolean flipX, boolean flipZ) {
        return new Blueprint.Voxel(x, y, z, block, flipX, flipZ, 0);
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
                parse(part("box", "1,0,2,1,0,2", "mirror_x", "stone")).voxels());
        assertEquals(List.of(voxel(1, 0, 2, "stone", false, false), voxel(1, 0, 3, "stone", false, true)),
                parse(part("box", "1,0,2,1,0,2", "mirror_z", "stone")).voxels());
        assertEquals(List.of(
                        voxel(1, 0, 2, "stone", false, false), voxel(6, 0, 2, "stone", true, false),
                        voxel(1, 0, 3, "stone", false, true), voxel(6, 0, 3, "stone", true, true)),
                parse(part("box", "1,0,2,1,0,2", "mirror_both", "stone")).voxels());
    }

    @Test
    void originalWinsWhereCopiesOverlap() throws BuildException {
        List<Blueprint.Voxel> voxels = parse(part("box", "0,0,0,7,0,0", "mirror_x", "stone")).voxels();
        assertEquals(8, voxels.size());
        assertTrue(voxels.stream().noneMatch(Blueprint.Voxel::flipX));
    }

    @Test
    void mixesBlocksTheSameWayEveryTimeAndCopiesThePicks() throws BuildException {
        String mixed = part("box", "0,0,0,3,4,4", "mirror_x", "stone", "stone", "cobblestone");
        List<Blueprint.Voxel> voxels = parse(mixed).voxels();
        assertEquals(voxels, parse(mixed).voxels());
        assertEquals(2, voxels.stream().map(Blueprint.Voxel::block).distinct().count());
        for (int i = 0; i < 100; i++) {
            assertEquals(voxels.get(i).block(), voxels.get(i + 100).block());
            assertEquals(7 - voxels.get(i).x(), voxels.get(i + 100).x());
        }
    }

    @Test
    void unchangedPartsStayTheSameWhenOthersChange() throws BuildException {
        String wall = part("box", "0,1,0,3,4,4", "none", "stone", "stone", "cobblestone");
        List<Blueprint.Voxel> before = parse(wall).voxels();
        List<Blueprint.Voxel> after = parse(part("box", "0,0,0,3,0,4", "none", "dirt", "sand"), wall).voxels();
        assertEquals(before, after.subList(after.size() - before.size(), after.size()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"lava", "minecraft:lava[level=0]", "TNT", "repeating_command_block", "fire", "nether_portal", "not_a_block"})
    void replacesDangerousAndUnknownBlocks(String block) throws BuildException {
        Blueprint blueprint = parse(part("box", "1,0,0,2,0,0", "mirror_x", block), box("0,1,0,0,1,0", "stone"));
        String id = BlockNames.id(block);
        assertEquals(List.of(new Blueprint.Replacement(id, id.equals("fire") ? "campfire" : "magenta_wool", 4)), blueprint.replacements());
        assertTrue(blueprint.voxels().stream().noneMatch(v -> v.block().contains(id) && !v.block().equals("campfire")));
    }

    @Test
    void changesOnlyReplacedBlocks() throws BuildException {
        BlockNames names = names(block -> block.matches("(oak_stairs|stone)(\\[facing=\\w+])?|stone_bricks|oak_planks"));
        String json = design(part("box", "0,0,0,3,0,0", "none", "marble_stairs[facing=north]"), box("0,1,0,3,1,0", "oak_stairs[facing=north]"));
        Blueprint before = Blueprint.parse(json, 10, 200, Map.of(), names);
        assertEquals(Set.of("oak_stairs[facing=north]"), before.voxels().stream().map(Blueprint.Voxel::block).collect(Collectors.toSet()));
        Blueprint after = before.replace("marble_stairs", "stone", names);
        assertEquals(List.of(new Blueprint.Replacement("marble_stairs", "stone", 4)), after.replacements());
        assertEquals(4, after.voxels().stream().filter(v -> v.block().equals("oak_stairs[facing=north]") && v.y() == 1).count());
        // Improving starts from the blocks that are there, and keeps the ones chosen on purpose.
        Blueprint improved = Blueprint.parse(names.corrected(after, json), 10, 200, Map.of(), names);
        assertEquals(List.of(), improved.replacements());
        assertEquals(after.voxels().stream().map(Blueprint.Voxel::block).toList(), improved.voxels().stream().map(Blueprint.Voxel::block).toList());
    }

    @Test
    void improvingKeepsTreesWhole() throws BuildException {
        BlockNames names = names(block -> !block.contains("mahogany"));
        String json = design(part("tree", "1,0,1,5,6,5", "none", "mahogany_log", "mahogany_leaves"));
        Blueprint tree = Blueprint.parse(json, 10, 200, Map.of(), names);
        assertEquals(2, tree.replacements().size());
        String corrected = names.corrected(tree.replace("mahogany_log", "stone", names).replace("mahogany_leaves", "dirt", names), json);
        assertTrue(corrected.contains("\"mahogany_log\",\"dirt\""), corrected);
        assertTrue(names.corrected(tree, json).contains("\"oak_log\",\"oak_leaves[persistent=true]\""));
    }

    @Test
    void replacingABlockKeepsTheMix() throws BuildException {
        Blueprint wrong = parse(part("box", "0,0,0,5,3,3", "none", "stone", "not_a_block"));
        Blueprint right = parse(part("box", "0,0,0,5,3,3", "none", "stone", "dirt"));
        assertEquals(wrong.voxels().stream().map(v -> v.instead() == null).toList(), right.voxels().stream().map(v -> v.block().equals("stone")).toList());
    }

    @Test
    void allowsHarmlessBlocksWithSimilarNames() throws BuildException {
        parse(box("0,0,0,0,0,0", "campfire[lit=true]"));
    }

    @ParameterizedTest
    @CsvSource({
            "'0,0,0,10,0,0',none", "'-1,0,0,0,0,0',none", "'0,10,0,0,0,0',none", "'8,0,0,8,0,0',mirror_x", "'0,0,6,0,0,6',mirror_both", "'0,0,6,0,0,6',turn_2",
            "'0,0,0,2000000000,0,0',none", "'-2000000000,0,0,2000000000,0,0',none",
    })
    void rejectsPartsOutsideTheBuild(String corners, String copies) {
        for (String shape : List.of("box", "line")) {
            BuildException e = assertThrows(BuildException.class, () -> parse(part(shape, corners, copies, "stone")));
            assertTrue(e.getMessage().contains(copies.equals("none") ? "bigger than 10" : "copied"), e.getMessage());
        }
    }

    @Test
    void limitsBlocksCountingCopiesAndOverlaps() throws BuildException {
        parse(box("0,0,0,9,1,9", "stone"));
        parse(part("box", "0,0,0,3,4,4", "mirror_x", "stone"));
        for (String[] parts : List.of(
                new String[]{box("0,0,0,9,1,9", "stone"), box("0,0,0,0,0,0", "stone")},
                new String[]{part("box", "0,0,0,7,2,4", "mirror_x", "stone"), box("0,0,0,0,0,0", "stone")},
                new String[]{box("0,0,0,9,9,9", "stone")})) {
            BuildException e = assertThrows(BuildException.class, () -> parse(parts));
            assertTrue(e.getMessage().contains("more than 200 blocks"), e.getMessage());
        }
    }

    @Test
    void limitsCellsScanned() {
        String big = "{\"name\":\"x\",\"size_x\":400,\"size_z\":400,\"parts\":[" + box("0,0,0,399,399,399", "stone") + "]}";
        BuildException e = assertThrows(BuildException.class, () -> Blueprint.parse(big, 400, 100, Map.of(), names(block -> true)));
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
                {"\"box\"", "\"torus\""}, {"\"up\"", "\"left\""}, {"\"none\"", "\"y\""}, {"\"copies\"", "\"mirror\""}, {"false", "\"no\""},
                {"[\"stone\"]", "[]"}, {"[\"stone\"]", "[null]"}, {"[\"stone\"]", "\"stone\""}, {"\"box\"", "\"ramp\""}}) {
            bad.add(good.replace(change[0], change[1]));
        }
        for (String json : bad) {
            BuildException e = assertThrows(BuildException.class, () -> Blueprint.parse(json, 10, 200, Map.of(), names(block -> true)), json);
            assertTrue(e.getMessage().contains("wasn't a complete design"), json);
        }
    }

    @Test
    void passesOnWhyNothingWasDesigned() {
        String json = "{\"problem\":\" I can't. \",\"name\":\"\",\"size_x\":0,\"size_z\":0,\"parts\":[]}";
        BuildException e = assertThrows(BuildException.class, () -> Blueprint.parse(json, 10, 200, Map.of(), names(block -> true)));
        assertEquals("The AI didn't design this. It said: I can't.", e.getMessage());
    }

    @Test
    void rejectsEmptyAndOversizedDesigns() {
        BuildException empty = assertThrows(BuildException.class, () -> parse());
        assertTrue(empty.getMessage().contains("was empty"));
        String wide = design(box("0,0,0,0,0,0", "stone")).replace("\"size_x\":8", "\"size_x\":11");
        BuildException big = assertThrows(BuildException.class, () -> Blueprint.parse(wide, 10, 200, Map.of(), names(block -> true)));
        assertTrue(big.getMessage().contains("bigger than"));
    }

    private static final SavedObject BENCH = new SavedObject(2, 1, 3, List.of(
            new SavedObject.Cell(0, 0, 0, "stone"), new SavedObject.Cell(1, 0, 2, "dirt")));

    private static Blueprint build(int size, Map<String, SavedObject> objects, String... parts) throws BuildException {
        String json = design(parts).replace("\"size_x\":8,\"size_z\":6", "\"size_x\":" + size + ",\"size_z\":" + size);
        return Blueprint.parse(json, 32, 20_000, objects, names(block -> !block.startsWith("not_a_block")));
    }

    private static String object(String corners, String direction, String copies, String name) {
        return part("object", corners, copies, name).replace("\"up\"", "\"" + direction + "\"");
    }

    /** Position and turns of every voxel of one block, as "x,y,z/turns" plus flips. */
    private static Set<String> where(Blueprint blueprint, String block) {
        return blueprint.voxels().stream().filter(v -> v.block().equals(block))
                .map(v -> v.x() + "," + v.y() + "," + v.z() + "/" + v.turns() + (v.flipX() ? "X" : "") + (v.flipZ() ? "Z" : ""))
                .collect(Collectors.toSet());
    }

    private static IntStream heights(Blueprint blueprint, int x, int z, String block) {
        return blueprint.voxels().stream()
                .filter(v -> v.x() == x && v.z() == z && v.block().startsWith(block)).mapToInt(Blueprint.Voxel::y);
    }

    private static int top(Blueprint blueprint, int x, int z, String block) {
        return heights(blueprint, x, z, block).max().orElseThrow();
    }

    private static int bottom(Blueprint blueprint, int x, int z, String block) {
        return heights(blueprint, x, z, block).min().orElseThrow();
    }

    private static int lowest(Blueprint blueprint, String block) {
        return blueprint.voxels().stream().filter(v -> v.block().equals(block)).mapToInt(Blueprint.Voxel::y).min().orElseThrow();
    }

    private static void assertFails(String message, Executable action) {
        BuildException e = assertThrows(BuildException.class, action);
        assertTrue(e.getMessage().contains(message), e.getMessage());
    }

    @Test
    void turnsAroundTheMiddle() throws BuildException {
        assertEquals(Set.of("1,0,2/0", "6,0,3/2"), where(parse(part("box", "1,0,2,1,0,2", "turn_2", "stone")), "stone"));
        assertEquals(List.of("1,2/0", "5,1/1", "6,5/2", "2,6/3"),
                build(8, Map.of(), part("box", "1,0,2,1,0,2", "turn_4", "stone")).voxels().stream()
                        .map(v -> v.x() + "," + v.z() + "/" + v.turns()).toList());
        assertFails("isn't square", () -> parse(part("box", "0,0,0,0,0,0", "turn_4", "stone")));
    }

    @ParameterizedTest
    @CsvSource({
            "up,'2,1,3/0','3,1,5/0'", "down,'2,1,3/0','3,1,5/0'", "south,'2,1,3/0','3,1,5/0'",
            "west,'4,1,3/1','2,1,4/1'", "north,'3,1,5/2','2,1,3/2'", "east,'2,1,4/3','4,1,3/3'",
    })
    void placesObjectsFacingTheirDirection(String direction, String stone, String dirt) throws BuildException {
        // Corners given high to low: only the lowest one matters.
        Blueprint blueprint = build(8, Map.of("bench", BENCH), object("7,7,7,2,1,3", direction, "none", " Bench "));
        assertEquals(Set.of(stone), where(blueprint, "stone"));
        assertEquals(Set.of(dirt), where(blueprint, "dirt"));
    }

    @Test
    void copiesTurnedObjects() throws BuildException {
        Map<String, SavedObject> objects = Map.of("bench", BENCH);
        String corners = "0,0,0,0,0,0";
        assertEquals(Set.of("2,0,0/1", "5,0,0/1X"), where(build(8, objects, object(corners, "west", "mirror_x", "bench")), "stone"));
        assertEquals(Set.of("2,0,0/1", "2,0,7/1Z"), where(build(8, objects, object(corners, "west", "mirror_z", "bench")), "stone"));
        // East is 3 turns, so each copy adds to that and wraps around.
        assertEquals(Set.of("0,0,1/3", "6,0,0/0", "7,0,6/1", "1,0,7/2"),
                where(build(8, objects, object(corners, "east", "turn_4", "bench")), "stone"));
    }
    @Test
    void rejectsUnknownAndOversizedObjects() {
        Map<String, SavedObject> objects = Map.of("bench", BENCH);
        assertFails("object that doesn't exist: chair", () -> build(8, objects, object("0,0,0,0,0,0", "up", "none", "chair")));
        assertFails("bigger than 32", () -> build(32, objects, object("31,0,0,31,0,0", "up", "none", "bench")));
        assertFails("bigger than 32", () -> build(32, objects, object("30,0,31,30,0,31", "up", "none", "bench")));
        assertFails("copied something outside", () -> build(8, objects, object("7,0,0,7,0,0", "up", "mirror_x", "bench")));
        assertFails("more than 1 blocks", () -> Blueprint.parse(design(object("0,0,0,0,0,0", "up", "none", "bench")),
                10, 1, objects, names(block -> true)));
    }

    @Test
    void leavesOutForbiddenAndUnknownObjectCells() throws BuildException {
        SavedObject trap = new SavedObject(4, 1, 1, List.of(
                new SavedObject.Cell(0, 0, 0, "minecraft:lava[level=0]"), new SavedObject.Cell(1, 0, 0, "not_a_block"),
                new SavedObject.Cell(2, 0, 0, "stone"), new SavedObject.Cell(3, 0, 0, "minecraft:oak_leaves[persistent=false]")));
        Blueprint blueprint = build(8, Map.of("trap", trap), object("0,0,0,0,0,0", "up", "none", "trap"));
        assertEquals(List.of("stone", "minecraft:oak_leaves[persistent=true]"),
                blueprint.voxels().stream().map(Blueprint.Voxel::block).toList());
    }

    @ParameterizedTest
    @CsvSource(delimiter = ' ', value = {
            "oak_leaves oak_leaves[persistent=true]",
            "oak_leaves[] oak_leaves[persistent=true]",
            "minecraft:oak_leaves[distance=7] minecraft:oak_leaves[distance=7,persistent=true]",
            "oak_leaves[distance=7,persistent=false] oak_leaves[distance=7,persistent=true]",
            "oak_leaves[persistent=true] oak_leaves[persistent=true]",
    })
    void keepsLeavesFromDecaying(String given, String placed) throws BuildException {
        List<String> tested = new ArrayList<>();
        String box = box("0,0,0,1,0,0", given);
        Blueprint blueprint = Blueprint.parse(design(box, box), 10, 200, Map.of(), names(tested::add));
        assertEquals(placed, blueprint.voxels().getFirst().block());
        assertEquals(List.of(placed), tested);
    }

    @Test
    void keepsGeneratedLeavesFromDecaying() throws BuildException {
        Blueprint blueprint = build(9, Map.of(), part("tree", "2,0,2,6,6,6", "none", "oak_log", "oak_leaves"));
        assertTrue(blueprint.voxels().stream().noneMatch(v -> v.block().equals("oak_leaves")));
        assertTrue(blueprint.voxels().stream().anyMatch(v -> v.block().equals("oak_leaves[persistent=true]")));
    }

    private static final String HILL = part("hill", "0,0,0,8,6,8", "none", "dirt");
    private static final String TREE = part("tree", "2,0,2,6,6,6", "none", "oak_log", "oak_leaves");

    @Test
    void treesLandOnHills() throws BuildException {
        Blueprint blueprint = build(9, Map.of(), HILL, TREE);
        assertEquals(top(blueprint, 4, 4, "dirt") + 1, bottom(blueprint, 4, 4, "oak_"));
        // Air clears nothing out of the ground.
        blueprint = build(9, Map.of(), HILL, box("4,7,4,4,7,4", "air"), TREE);
        assertEquals(top(blueprint, 4, 4, "dirt") + 1, bottom(blueprint, 4, 4, "oak_"));
    }

    @Test
    void foundationsAndHeightStopSettling() throws BuildException {
        Blueprint onFloor = build(9, Map.of(), HILL, box("0,6,0,8,6,8", "stone"),
                part("tree", "2,7,2,6,13,6", "none", "oak_log", "oak_leaves"));
        assertEquals(7, bottom(onFloor, 4, 4, "oak_"));
        Blueprint above = build(9, Map.of(), HILL, part("tree", "2,12,2,6,18,6", "none", "oak_log", "oak_leaves"));
        assertEquals(12, bottom(above, 4, 4, "oak_"));
    }

    @Test
    void objectsStandOnTheLowestColumn() throws BuildException {
        Blueprint blueprint = build(8, Map.of("bench", new SavedObject(2, 1, 3, List.of(
                        new SavedObject.Cell(0, 0, 0, "stone"), new SavedObject.Cell(1, 0, 2, "stone")))),
                part("terrain", "0,1,0,0,1,7", "none", "grass_block"), part("terrain", "1,4,0,7,4,7", "none", "grass_block"),
                object("0,0,0,0,0,0", "up", "none", "bench"));
        assertEquals(Set.of("0,2,0/0", "1,2,2/0"), where(blueprint, "stone"));
    }

    @Test
    void rocksSinkIntoTheGround() throws BuildException {
        String rock = part("rock", "1,4,1,5,7,5", "none", "stone");
        assertEquals(3, lowest(build(8, Map.of(), part("terrain", "0,3,0,7,3,7", "none", "dirt"), rock), "stone"));
        assertEquals(0, lowest(build(8, Map.of(), part("terrain", "0,0,0,7,0,7", "none", "dirt"),
                part("rock", "1,1,1,5,4,5", "none", "stone")), "stone"));
    }

    @Test
    void eachCopySettlesOnItsOwnGround() throws BuildException {
        Blueprint blueprint = build(16, Map.of(),
                part("terrain", "0,0,0,7,1,15", "none", "dirt"), part("terrain", "8,4,0,15,5,15", "none", "dirt"),
                part("tree", "1,2,2,5,8,6", "mirror_x", "oak_log", "oak_leaves"));
        for (int x : new int[]{3, 12}) {
            assertEquals(top(blueprint, x, 4, "dirt") + 1, bottom(blueprint, x, 4, "oak_"));
        }
    }

    @Test
    void limitsApplyToGeneratedParts() {
        assertFails("more than 200 blocks", () -> parse(part("terrain", "0,0,0,7,9,5", "mirror_x", "stone")));
        String huge = "{\"name\":\"x\",\"size_x\":400,\"size_z\":400,\"parts\":["
                + part("terrain", "0,0,0,399,399,399", "none", "stone") + "]}";
        assertFails("too complicated", () -> Blueprint.parse(huge, 400, 100, Map.of(), names(block -> true)));
    }

    @Test
    void measuresTheSpaceItFills() {
        Blueprint.Bounds box = new Blueprint("x", List.of(new Blueprint.Voxel(2, 5, 9, "stone", false, false, 0),
                new Blueprint.Voxel(4, 1, 9, "stone", false, false, 0)), 1).bounds();
        assertEquals(new Blueprint.Bounds(2, 1, 9, 4, 5, 9), box);
        assertEquals("3 x 5 x 1", box.size());
    }
}
