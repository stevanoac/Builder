package dev.stevanoac.builder.design;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BlockNamesTest {

    private static final List<String> REAL = List.of("tnt", "bricks", "gold_block", "oak_planks", "stone_bricks", "cobblestone",
            "quartz_block", "smooth_quartz", "gray_concrete", "dark_oak_planks", "magenta_wool", "glass", "slime_block", "oak_slab",
            "oak_stairs", "stone_brick_stairs", "prismarine_stairs", "iron_chain", "short_grass", "lantern", "campfire", "oak_wall_sign",
            "oak_sign", "oak_leaves", "dirt_path");
    private static final BlockNames NAMES = new BlockNames(REAL, block -> {
        String[] parts = block.split("[\\[\\]]");
        if (parts.length == 0 || !REAL.contains(parts[0].replace("minecraft:", ""))) {
            return false;
        }
        return parts.length == 1 || List.of(parts[1].split(",")).stream().allMatch(state -> parts[0].endsWith("stairs")
                ? state.matches("facing=(north|south)|half=top") : parts[0].endsWith("chain") ? state.matches("axis=[xyz]")
                : parts[0].endsWith("leaves") && state.matches("persistent=\\w+"));
    });

    @ParameterizedTest
    @CsvSource(delimiter = ' ', value = {
            "chain[axis=y] iron_chain[axis=y]", "chains iron_chain", "minecraft:chain iron_chain", "grass short_grass",
            "stone_brick stone_bricks", "grey_concrete gray_concrete", "cobble_stone cobblestone", "smooth_quartz_block smooth_quartz",
            "gold gold_block", "glass_block glass", "oak_stairs[facing=north,shape=odd,half=top] oak_stairs[facing=north,half=top]",
            "oak_planks[axis=y] oak_planks", "sign oak_sign",
    })
    void knowsWhatWasMeant(String written, String block) {
        assertEquals(new BlockNames.Match(block, null), NAMES.find(written));
        assertTrue(NAMES.explain(written) != null);
    }

    @ParameterizedTest
    @CsvSource(delimiter = ' ', value = {
            "marble_stairs[facing=south,half=bottom] oak_stairs[facing=south]", "dark_prismarine_stairs prismarine_stairs",
            "infested_stone_bricks stone_bricks", "dark_oak_wood_planks dark_oak_planks", "cobblestome cobblestone",
            "hanging_lantern lantern", "redwood_wall_sign oak_wall_sign", "marble magenta_wool", "marble_block magenta_wool",
            "tnt magenta_wool", "lava[level=0] magenta_wool", "fire campfire", "redwood_leaves oak_leaves[persistent=true]",
            "[] magenta_wool",
    })
    void picksTheClosestOrAPlaceholder(String written, String block) {
        assertEquals(block, NAMES.find(written).block());
        assertEquals(BlockNames.id(written), BlockNames.id(NAMES.find(written).instead()));
    }

    @Test
    void leavesRealBlocksAlone() {
        assertEquals(new BlockNames.Match("minecraft:oak_stairs[facing=north]", null), NAMES.find("minecraft:oak_stairs[facing=north]"));
        assertNull(NAMES.explain("minecraft:oak_stairs[facing=north]"));
        assertNull(NAMES.explain("oak_leaves"));
    }

    @ParameterizedTest
    @ValueSource(strings = {":fire", "fire[\n]", "minecraft:fire[]", ":tnt", "tnt[\nunstable=true]", "fire{}", "Minecraft:Fire"})
    void oddSpellingsDontGetAroundTheForbiddenList(String written) {
        BlockNames accepting = new BlockNames(List.of("stone"), block -> true);
        assertTrue(List.of("campfire", "magenta_wool").contains(BlockNames.id(accepting.find(written).block())), accepting.find(written).toString());
    }

    @Test
    void neverOffersForbiddenBlocks() {
        assertFalse(NAMES.search("tnt", 50).contains("tnt"));
        assertFalse(NAMES.suggest("tnt", 50).contains("tnt"));
        assertEquals(List.of("oak_planks", "dark_oak_planks"), NAMES.search("Oak planks", 50));
        assertEquals("oak_stairs", NAMES.suggest("marble_stairs", 50).getFirst());
        assertTrue(NAMES.suggest("marble", 50).contains("stone_bricks"));
    }

    @Test
    void readsNamesAsSoonAsAPartIsWritten() {
        BlockNames.Reader reader = new BlockNames.Reader();
        List<String> found = new ArrayList<>();
        String json = "{\"parts\":[{\"copies\":\"none\",\"blocks\":[\"Chain[axis=y]\", \"stone\"]},{\"blocks\": [ \"chain[axis=x]\",\"dirt\" ]}]}";
        for (char letter : json.toCharArray()) {
            found.addAll(reader.add(String.valueOf(letter)));
        }
        assertEquals(List.of("chain[axis=y]", "stone", "dirt"), found);
        assertEquals(List.of("chain[axis=y]", "stone", "dirt"), new BlockNames.Reader().add(json));
    }
}
