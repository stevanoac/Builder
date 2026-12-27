package dev.stevanoac.builder.design;

import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PictureTest {

    // Pure channels stay recognisable however they are shaded.
    private static final int RED = 0xFF0000, GREEN = 0x00FF00, BLUE = 0x0000FF;
    private static final Map<String, Integer> COLOURS = Map.of("red", RED, "green", GREEN, "blue", BLUE);
    private static final int SOUTH_EAST = 0, NORTH_WEST = 1, FRONT = 2, TOP = 3;

    private static Blueprint.Voxel block(int x, int y, int z, String id) {
        return new Blueprint.Voxel(x, y, z, id, false, false, 0);
    }

    private static List<BufferedImage> draw(Blueprint.Voxel... voxels) {
        return Picture.views(List.of(voxels), COLOURS::get).stream().map(PictureTest::read).toList();
    }

    private static BufferedImage read(byte[] png) {
        try {
            return ImageIO.read(new ByteArrayInputStream(png));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Mean {x, y} of the pixels that are only this channel, or null if there are none. */
    private static double[] where(BufferedImage image, int channel) {
        double x = 0, y = 0;
        int count = 0;
        for (int j = 0; j < image.getHeight(); j++) {
            for (int i = 0; i < image.getWidth(); i++) {
                int rgb = image.getRGB(i, j) & 0xFFFFFF;
                if (rgb != 0 && (rgb & ~channel) == 0) {
                    x += i;
                    y += j;
                    count++;
                }
            }
        }
        return count == 0 ? null : new double[]{x / count, y / count};
    }

    @Test
    void everyViewIsTurnedTheRightWay() {
        // An L on flat ground: blue north-west, green north-east, red south-east.
        List<BufferedImage> views = draw(block(0, 0, 0, "blue"), block(4, 0, 0, "green"), block(4, 0, 4, "red"));
        for (BufferedImage view : views) {
            assertTrue(view.getWidth() <= 768 && view.getHeight() <= 768);
        }
        assertEquals(4, views.size());

        BufferedImage se = views.get(SOUTH_EAST), nw = views.get(NORTH_WEST);
        assertTrue(where(se, RED)[1] > where(se, BLUE)[1], "south-east is nearest");
        assertTrue(where(se, GREEN)[0] > where(se, RED)[0], "north-east is on the right");
        assertTrue(where(nw, BLUE)[1] > where(nw, RED)[1], "north-west is nearest");
        assertTrue(where(nw, GREEN)[0] < where(nw, BLUE)[0], "north-east is on the left");

        BufferedImage top = views.get(TOP);
        assertTrue(where(top, BLUE)[0] < where(top, GREEN)[0], "east is right");
        assertTrue(where(top, GREEN)[1] < where(top, RED)[1], "north is up");
    }

    @Test
    void frontHasEastRightAndUpUp() {
        BufferedImage front = draw(block(0, 0, 0, "blue"), block(3, 2, 0, "red")).get(FRONT);
        assertTrue(where(front, RED)[0] > where(front, BLUE)[0]);
        assertTrue(where(front, RED)[1] < where(front, BLUE)[1]);
    }

    @Test
    void nearerBlocksHideFartherOnes() {
        // Listed near first, so painting in list order would fail.
        assertEquals(null, where(draw(block(1, 1, 1, "red"), block(0, 0, 0, "blue")).get(SOUTH_EAST), BLUE));
        assertEquals(null, where(draw(block(0, 1, 0, "blue"), block(1, 0, 1, "red")).get(NORTH_WEST), RED));
        assertEquals(null, where(draw(block(0, 0, 1, "red"), block(0, 0, 0, "blue")).get(FRONT), BLUE));
        assertEquals(null, where(draw(block(0, 1, 0, "red"), block(0, 0, 0, "blue")).get(TOP), BLUE));
    }

    @Test
    void aFloatingBlockStandsApart() {
        List<BufferedImage> views = draw(block(0, 0, 0, "blue"), block(0, 3, 0, "red"));
        for (BufferedImage view : views.subList(0, TOP)) {
            assertTrue(where(view, RED) != null && where(view, BLUE) != null);
        }
        BufferedImage front = views.get(FRONT);
        assertEquals(front.getRGB(0, 0), front.getRGB(front.getWidth() / 2, front.getHeight() / 2), "background in the gap");
    }

    @Test
    void airIsNotDrawn() {
        assertTrue(Picture.views(List.of(), id -> RED).isEmpty());
        assertTrue(Picture.views(List.of(block(0, 0, 0, "air"), block(1, 0, 0, "minecraft:cave_air"),
                block(2, 0, 0, "void_air[]")), id -> RED).isEmpty());
    }

    @Test
    void onlyTheShapeMattersNotWhereItIs() {
        List<byte[]> here = Picture.views(List.of(block(0, 0, 0, "red"), block(2, 1, 3, "blue")), COLOURS::get);
        List<byte[]> there = Picture.views(List.of(block(-41, -70, -9, "red"), block(-39, -69, -6, "blue")), COLOURS::get);
        for (int i = 0; i < 4; i++) {
            assertArrayEquals(here.get(i), there.get(i));
        }
    }

    @Test
    void hugeSparseBuildsFit() {
        for (int far : new int[]{255, 2000}) {
            for (BufferedImage view : draw(block(0, 0, 0, "blue"), block(far, far, far, "red"), block(far, 0, 0, "green"))) {
                assertTrue(view.getWidth() <= 768 && view.getHeight() <= 768);
            }
        }
    }

    @Test
    void asksForEachColourOnce() {
        List<String> asked = new ArrayList<>();
        Picture.views(List.of(block(0, 0, 0, "stone"), block(1, 0, 0, "stone"), block(2, 0, 0, "oak_log[axis=x]")), id -> {
            asked.add(id);
            return 0x808080;
        });
        assertEquals(List.of("stone", "oak_log[axis=x]"), asked);
    }
}
