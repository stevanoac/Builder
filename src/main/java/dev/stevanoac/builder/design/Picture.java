package dev.stevanoac.builder.design;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.ToIntFunction;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageOutputStream;

/** Draws a design as flat-coloured cubes, so an AI can look at it and find mistakes. */
public final class Picture {

    private static final int MAX_SIDE = 768, MARGIN = 8, BACKGROUND = 0xAAB6C4, AIR = -1;

    private record Cube(int x, int y, int z, int rgb) {}

    private Picture() {
    }

    /** PNG files in this order: from the south-east corner, from the north-west corner, the front seen from the south, the top. */
    public static List<byte[]> views(List<Blueprint.Voxel> voxels, ToIntFunction<String> colour) {
        Map<String, Integer> colours = new HashMap<>();
        List<Cube> cubes = new ArrayList<>();
        for (Blueprint.Voxel voxel : voxels) {
            int rgb = colours.computeIfAbsent(voxel.block(), block -> isAir(block) ? AIR : colour.applyAsInt(block) & 0xFFFFFF);
            if (rgb != AIR) {
                cubes.add(new Cube(voxel.x(), voxel.y(), voxel.z(), rgb));
            }
        }
        if (cubes.isEmpty()) {
            return List.of();
        }
        return List.of(corner(cubes, 1), corner(cubes, -1), straight(cubes, false), straight(cubes, true));
    }

    private static boolean isAir(String block) {
        return block.replaceFirst("\\[.*", "").replaceFirst("^minecraft:", "").matches("(cave_|void_)?air");
    }

    /** 2:1 isometric from the south-east; turn -1 swings the camera round to the north-west. */
    private static byte[] corner(List<Cube> cubes, int turn) {
        int minU = Integer.MAX_VALUE, maxU = Integer.MIN_VALUE, minV = Integer.MAX_VALUE, maxV = Integer.MIN_VALUE;
        for (Cube c : cubes) {
            int u = turn * (c.x - c.z), v = turn * (c.x + c.z) - 2 * c.y;
            minU = Math.min(minU, u);
            maxU = Math.max(maxU, u);
            minV = Math.min(minV, v);
            maxV = Math.max(maxV, v);
        }
        // w is half a block's width on screen; u counts in w, v in half w.
        int across = maxU - minU + 2, down = maxV - minV + 4;
        int w = Math.clamp((long) ((MAX_SIDE - 2 * MARGIN) / Math.max(across, down / 2.0)), 1, 12);
        int[][][] sprites = {sprite(w, 0), sprite(w, 1)};
        Canvas canvas = new Canvas(across * w + 2 * MARGIN, (down * w + 1) / 2 + 2 * MARGIN);
        for (int i = 0; i < cubes.size(); i++) {
            Cube c = cubes.get(i);
            int u = turn * (c.x - c.z), v = (turn * (c.x + c.z) - 2 * c.y - minV) * w;
            int left = MARGIN + (u - minU) * w, top = MARGIN + v / 2;
            int depth = turn * (c.x + c.z) + c.y;
            int[] shades = {c.rgb, shade(c.rgb, 0.78), shade(c.rgb, 0.58)};
            for (int[] pixel : sprites[v & 1]) {
                canvas.plot(left + pixel[0], top + pixel[1], depth, i, shades[pixel[2]]);
            }
        }
        return canvas.png(2 * w, 2);
    }

    /** The pixels of one cube as {x, y, face}: 0 top, 1 left, 2 right. half is 1 when the cube starts half a pixel low. */
    private static int[][] sprite(int w, int half) {
        List<int[]> pixels = new ArrayList<>();
        for (int y = 0; y <= 2 * w; y++) {
            for (int x = 0; x < 2 * w; x++) {
                double across = x + 0.5 - w, down = y + 0.5 - half / 2.0, slope = Math.abs(across) / 2;
                if (down >= slope && down <= w - slope) {
                    pixels.add(new int[]{x, y, 0});
                } else if (down > w - slope && down <= 2 * w - slope) {
                    pixels.add(new int[]{x, y, across < 0 ? 1 : 2});
                }
            }
        }
        return pixels.toArray(int[][]::new);
    }

    /** Looking straight north (the front) or straight down (the top); nearer is lighter. */
    private static byte[] straight(List<Cube> cubes, boolean fromTop) {
        int minU = Integer.MAX_VALUE, maxU = Integer.MIN_VALUE, minV = Integer.MAX_VALUE, maxV = Integer.MIN_VALUE;
        int far = Integer.MAX_VALUE, near = Integer.MIN_VALUE;
        for (Cube c : cubes) {
            int v = fromTop ? c.z : -c.y, depth = fromTop ? c.y : c.z;
            minU = Math.min(minU, c.x);
            maxU = Math.max(maxU, c.x);
            minV = Math.min(minV, v);
            maxV = Math.max(maxV, v);
            far = Math.min(far, depth);
            near = Math.max(near, depth);
        }
        int across = maxU - minU + 1, down = maxV - minV + 1;
        int size = Math.clamp((MAX_SIDE - 2 * MARGIN) / Math.max(across, down), 1, 24);
        Canvas canvas = new Canvas(across * size + 2 * MARGIN, down * size + 2 * MARGIN);
        for (int i = 0; i < cubes.size(); i++) {
            Cube c = cubes.get(i);
            int v = fromTop ? c.z : -c.y, depth = fromTop ? c.y : c.z;
            int rgb = shade(c.rgb, near == far ? 1 : 0.65 + 0.35 * (depth - far) / (near - far));
            int left = MARGIN + (c.x - minU) * size, top = MARGIN + (v - minV) * size;
            for (int y = top; y < top + size; y++) {
                for (int x = left; x < left + size; x++) {
                    canvas.plot(x, y, depth, i, rgb);
                }
            }
        }
        return canvas.png(size, 1);
    }

    private static int shade(int rgb, double light) {
        return (int) ((rgb >> 16) * light) << 16 | (int) ((rgb >> 8 & 0xFF) * light) << 8 | (int) ((rgb & 0xFF) * light);
    }

    /** Pixels with a depth buffer; owner is the cube's index + 1, 0 for background. */
    private static final class Canvas {
        private final int width, height;
        private final int[] pixels, depths, owners;

        Canvas(int width, int height) {
            this.width = width;
            this.height = height;
            pixels = new int[width * height];
            depths = new int[width * height];
            owners = new int[width * height];
        }

        void plot(int x, int y, int depth, int cube, int rgb) {
            int i = y * width + x;
            if (owners[i] == 0 || depth > depths[i]) {
                owners[i] = cube + 1;
                depths[i] = depth;
                pixels[i] = rgb;
            }
        }

        /** Outlines cubes if they're big enough, stronger where the depth differs by more than step. */
        byte[] png(int blockPixels, int step) {
            byte[] lines = new byte[pixels.length];
            for (int i = 0; blockPixels >= 6 && i < pixels.length - width; i++) {
                line(i, i + 1, step, lines);
                line(i, i + width, step, lines);
            }
            for (int i = 0; i < pixels.length; i++) {
                pixels[i] = owners[i] == 0 ? BACKGROUND : lines[i] == 0 ? pixels[i] : outline(pixels[i], lines[i] == 2);
            }
            BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
            image.setRGB(0, 0, width, height, pixels, 0, width);
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (MemoryCacheImageOutputStream out = new MemoryCacheImageOutputStream(bytes)) {
                ImageIO.write(shrunk(image), "png", out);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            return bytes.toByteArray();
        }

        private static int outline(int rgb, boolean strong) {
            // A darker line wouldn't show on black blocks.
            if (Math.max(rgb >> 16, Math.max(rgb >> 8 & 0xFF, rgb & 0xFF)) < 40) {
                return rgb + (strong ? 0x404040 : 0x282828);
            }
            return shade(rgb, strong ? 0.5 : 0.8);
        }

        private void line(int i, int j, int step, byte[] lines) {
            if (owners[i] == owners[j]) {
                return;
            }
            int at = owners[i] != 0 ? i : j;
            boolean strong = owners[i] == 0 || owners[j] == 0 || Math.abs(depths[i] - depths[j]) > step;
            lines[at] = (byte) Math.max(lines[at], strong ? 2 : 1);
        }

        // Only builds far wider than 256 blocks don't fit at one pixel per block.
        private static BufferedImage shrunk(BufferedImage image) {
            double scale = (double) MAX_SIDE / Math.max(image.getWidth(), image.getHeight());
            if (scale >= 1) {
                return image;
            }
            BufferedImage small = new BufferedImage(Math.max(1, (int) (image.getWidth() * scale)),
                    Math.max(1, (int) (image.getHeight() * scale)), BufferedImage.TYPE_INT_RGB);
            Graphics2D graphics = small.createGraphics();
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            graphics.drawImage(image, 0, 0, small.getWidth(), small.getHeight(), null);
            graphics.dispose();
            return small;
        }
    }
}
