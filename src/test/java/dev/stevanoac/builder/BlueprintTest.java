package dev.stevanoac.builder;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class BlueprintTest {

    private static Blueprint parse(String boxes) throws BuildException {
        return Blueprint.parse("{\"name\":\"Test\",\"boxes\":[" + boxes + "]}", 10, 200, block -> !block.equals("not_a_block"));
    }

    private static String box(String corners, String block, boolean hollow) {
        String[] c = corners.split(",");
        return "{\"x1\":%s,\"y1\":%s,\"z1\":%s,\"x2\":%s,\"y2\":%s,\"z2\":%s,\"block\":\"%s\",\"hollow\":%s}"
                .formatted(c[0], c[1], c[2], c[3], c[4], c[5], block, hollow);
    }

    @Test
    void sortsCornersAndKeepsOrder() throws BuildException {
        Blueprint blueprint = parse(box("4,3,2,0,1,0", "Stone", false) + "," + box("1,1,1,1,1,1", "air", false));
        assertEquals(new Blueprint.Box(0, 1, 0, 4, 3, 2, "stone", false), blueprint.boxes().get(0));
        assertEquals("air", blueprint.boxes().get(1).block());
    }

    @Test
    void countsOnlyTheShellOfHollowBoxes() throws BuildException {
        assertEquals(26, parse(box("0,0,0,2,2,2", "stone", true)).boxes().get(0).blockCount());
        assertEquals(1, parse(box("0,0,0,0,0,0", "stone", true)).boxes().get(0).blockCount());
    }

    @ParameterizedTest
    @ValueSource(strings = {"lava", "minecraft:lava[level=0]", "TNT", "repeating_command_block", "fire", "nether_portal", "not_a_block"})
    void rejectsDangerousAndUnknownBlocks(String block) {
        assertThrows(BuildException.class, () -> parse(box("0,0,0,0,0,0", block, false)));
    }

    @Test
    void allowsHarmlessBlocksWithSimilarNames() throws BuildException {
        parse(box("0,0,0,0,0,0", "campfire[lit=true]", false));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0,0,0,10,0,0", "-1,0,0,0,0,0", "0,0,0,9,9,9", "0,0,0,1.5,0,0", "0,0,0,99999999999,0,0"})
    void rejectsBadSizes(String corners) {
        assertThrows(BuildException.class, () -> parse(box(corners, "stone", false)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "null", "[]", "{}", "{\"name\":\"x\",\"boxes\":[]}", "{\"name\":\"x\",\"boxes\":[{}]}", "{\"name\":\"x\",\"boxes\":[{\"x1\":"})
    void rejectsBrokenAnswers(String json) {
        assertThrows(BuildException.class, () -> Blueprint.parse(json, 10, 200, block -> true));
    }
}
