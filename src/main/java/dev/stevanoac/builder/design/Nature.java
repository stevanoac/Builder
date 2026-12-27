package dev.stevanoac.builder.design;

import dev.stevanoac.builder.error.BuildException;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

/** Generates trees, rocks and ground that fill a part's box. */
final class Nature {

    interface Out {
        void accept(int x, int y, int z, String block) throws BuildException;
    }

    private Nature() {
    }

    /** Fills part's bounding box (corners may be unsorted) with one generated thing. Never emits outside the box and never emits the same cell twice. */
    static void grow(Part part, List<String> blocks, Random random, Out out) throws BuildException {
        int x = Math.min(part.x1(), part.x2()), y = Math.min(part.y1(), part.y2()), z = Math.min(part.z1(), part.z2());
        int sx = Math.abs(part.x2() - part.x1()) + 1;
        int sy = Math.abs(part.y2() - part.y1()) + 1;
        int sz = Math.abs(part.z2() - part.z1()) + 1;
        Out local = (i, j, k, block) -> out.accept(x + i, y + j, z + k, block);
        Noise noise = new Noise(random.nextLong());
        switch (part.shape()) {
            case TREE, PINE, PALM -> new Tree(sx, sy, sz, blocks, random, noise).grow(part.shape(), local);
            case ROCK -> rock(sx, sy, sz, blocks, random, noise, local);
            case HILL -> ground(hill(sx, sy, sz, noise), sx, sz, blocks, local);
            case TERRAIN -> ground(terrain(sx, sy, sz, noise), sx, sz, blocks, local);
            default -> throw new IllegalArgumentException("Not a nature shape: " + part.shape());
        }
    }

    /** Smooth value noise in [0, 1], one feature per unit of distance. */
    private record Noise(long seed) {

        double at(double x, double y, double z) {
            int i = (int) Math.floor(x), j = (int) Math.floor(y), k = (int) Math.floor(z);
            double u = smooth(x - i), v = smooth(y - j), w = smooth(z - k);
            return mix(mix(mix(value(i, j, k), value(i + 1, j, k), u), mix(value(i, j + 1, k), value(i + 1, j + 1, k), u), v),
                    mix(mix(value(i, j, k + 1), value(i + 1, j, k + 1), u), mix(value(i, j + 1, k + 1), value(i + 1, j + 1, k + 1), u), v),
                    w);
        }

        private double value(int x, int y, int z) {
            long h = seed + x * 0x9E3779B97F4A7C15L + y * 0xC2B2AE3D27D4EB4FL + z * 0x165667B19E3779F9L;
            h = (h ^ h >>> 30) * 0xBF58476D1CE4E5B9L;
            h = (h ^ h >>> 27) * 0x94D049BB133111EBL;
            return ((h ^ h >>> 31) >>> 11) * 0x1.0p-53;
        }

        private static double smooth(double t) {
            return t * t * (3 - 2 * t);
        }

        private static double mix(double a, double b, double t) {
            return a + (b - a) * t;
        }
    }

    private static final class Cells {
        private int[] items = new int[64];
        private int size;

        void add(int item) {
            if (size == items.length) {
                items = Arrays.copyOf(items, size * 2);
            }
            items[size++] = item;
        }
    }

    private interface Visit {
        void accept(int x, int y, int z) throws BuildException;
    }

    private static void neighbours(int cell, int sx, int sy, int sz, Visit visit) throws BuildException {
        int x = cell % sx, z = cell / sx % sz, y = cell / sx / sz;
        if (x > 0) visit.accept(x - 1, y, z);
        if (x < sx - 1) visit.accept(x + 1, y, z);
        if (y > 0) visit.accept(x, y - 1, z);
        if (y < sy - 1) visit.accept(x, y + 1, z);
        if (z > 0) visit.accept(x, y, z - 1);
        if (z < sz - 1) visit.accept(x, y, z + 1);
    }

    // Flooding outward from the middle is what guarantees the boulder is one solid piece.
    private static void rock(int sx, int sy, int sz, List<String> blocks, Random random, Noise noise, Out out)
            throws BuildException {
        double centreY = sy * 0.38;
        double[][] facets = new double[4][];
        for (int i = 0; i < facets.length; i++) {
            double angle = (i + random.nextDouble()) * Math.PI / 2, lift = 0.2 + random.nextDouble() * 0.7;
            double flat = Math.sqrt(1 - lift * lift);
            facets[i] = new double[]{Math.cos(angle) * flat, lift, Math.sin(angle) * flat, 0.74 + random.nextDouble() * 0.2};
        }
        byte[] seen = new byte[sx * sy * sz];
        Cells queue = new Cells();
        Visit inside = (x, y, z) -> {
            int cell = (y * sz + z) * sx + x;
            if (seen[cell] != 0) {
                return;
            }
            seen[cell] = 1;
            // The lowest layer also takes the outline of the one above, so nothing overhangs the ground.
            if (inRock(x, y, z, sx, sy, sz, centreY, facets, noise)
                    || y == 0 && sy > 1 && inRock(x, 1, z, sx, sy, sz, centreY, facets, noise)) {
                queue.add(cell);
            }
        };
        int start = ((int) centreY * sz + sz / 2) * sx + sx / 2;
        seen[start] = 1;
        queue.add(start);
        for (int head = 0; head < queue.size; head++) {
            int cell = queue.items[head];
            int x = cell % sx, z = cell / sx % sz, y = cell / sx / sz;
            out.accept(x, y, z, patch(blocks, noise, x, y, z));
            neighbours(cell, sx, sy, sz, inside);
        }
    }

    private static boolean inRock(int x, int y, int z, int sx, int sy, int sz, double centreY, double[][] facets,
                                  Noise noise) {
        double a = (x + 0.5) * 2 / sx - 1, c = (z + 0.5) * 2 / sz - 1;
        double up = y + 0.5 - centreY;
        // Squashed below the middle, so the sides drop almost straight into a wide base.
        double b = up > 0 ? up / (sy - centreY) : up / centreY * 0.6;
        double d = Math.sqrt(a * a + b * b + c * c);
        if (d < 1e-9) {
            return true;
        }
        for (double[] f : facets) {
            if (a * f[0] + b * f[1] + c * f[2] > f[3]) {
                return false;
            }
        }
        double lumps = noise.at(a / d * 1.7 + 11, b / d * 1.7, c / d * 1.7);
        double grain = noise.at(a * 3.5, b * 3.5 + 23, c * 3.5);
        return d <= 0.6 + 0.52 * lumps + 0.16 * grain;
    }

    private static String patch(List<String> blocks, Noise noise, int x, int y, int z) {
        int best = 0;
        double most = -1;
        for (int i = 0; blocks.size() > 1 && i < blocks.size(); i++) {
            double value = noise.at(x / 2.6 + i * 37, y / 2.6, z / 2.6);
            if (value > most) {
                most = value;
                best = i;
            }
        }
        return blocks.get(best);
    }

    /** Height of each column's top block, -1 where there is none. */
    private static int[] hill(int sx, int sy, int sz, Noise noise) {
        int[] tops = new int[sx * sz];
        double scale = Math.max(4, Math.min(sx, sz) / 5.0);
        for (int z = 0; z < sz; z++) {
            for (int x = 0; x < sx; x++) {
                double a = (x + 0.5) * 2 / sx - 1, c = (z + 0.5) * 2 / sz - 1;
                double r = Math.sqrt(a * a + c * c);
                double u = r == 0 ? 0 : a / r, v = r == 0 ? 0 : c / r;
                double edge = 0.62 + 0.3 * noise.at(u * 1.6, v * 1.6, 0) + 0.08 * noise.at(u * 4, v * 4, 5);
                double t = r / edge;
                if (t >= 1) {
                    tops[z * sx + x] = -1;
                    continue;
                }
                double profile = (Math.cos(Math.PI * t) + 1) / 2;
                double bump = (noise.at(x / scale, 9, z / scale) - 0.5) * 0.7 * Math.sqrt(profile * (1 - profile));
                tops[z * sx + x] = (int) Math.round(Math.clamp(profile + bump, 0, 1) * (sy - 1));
            }
        }
        return tops;
    }

    private static int[] terrain(int sx, int sy, int sz, Noise noise) {
        double[] raw = new double[sx * sz];
        double scale = Math.max(Math.max(8, 2.5 * sy), Math.max(sx, sz) / 4.0);
        double low = 2, high = -1;
        for (int z = 0; z < sz; z++) {
            for (int x = 0; x < sx; x++) {
                double value = 0.8 * noise.at(x / scale, 0, z / scale) + 0.2 * noise.at(x / scale * 2.7, 3, z / scale * 2.7);
                raw[z * sx + x] = value;
                low = Math.min(low, value);
                high = Math.max(high, value);
            }
        }
        int[] tops = new int[sx * sz];
        for (int i = 0; i < tops.length; i++) {
            tops[i] = high > low ? (int) Math.round((raw[i] - low) / (high - low) * (sy - 1)) : sy - 1;
        }
        if (Math.max(sx, sz) >= 4 * sy) {
            // Two sweeps cap every step between neighbours at one block.
            for (int i = 0; i < tops.length; i++) {
                if (i % sx > 0) tops[i] = Math.min(tops[i], tops[i - 1] + 1);
                if (i >= sx) tops[i] = Math.min(tops[i], tops[i - sx] + 1);
            }
            for (int i = tops.length - 1; i >= 0; i--) {
                if (i % sx < sx - 1) tops[i] = Math.min(tops[i], tops[i + 1] + 1);
                if (i < tops.length - sx) tops[i] = Math.min(tops[i], tops[i + sx] + 1);
            }
        }
        return tops;
    }

    private static void ground(int[] tops, int sx, int sz, List<String> blocks, Out out) throws BuildException {
        String surface = blocks.getFirst();
        String under = blocks.get(Math.min(1, blocks.size() - 1));
        String deep = blocks.get(Math.min(2, blocks.size() - 1));
        for (int z = 0; z < sz; z++) {
            for (int x = 0; x < sx; x++) {
                int top = tops[z * sx + x];
                for (int y = 0; y <= top; y++) {
                    out.accept(x, y, z, y == top ? surface : y >= top - 3 ? under : deep);
                }
            }
        }
    }

    private static boolean isTrunk(String block) {
        String id = id(block);
        return id.endsWith("_log") || id.endsWith("_wood") || id.endsWith("_stem") || id.endsWith("_hyphae")
                || id.equals("bamboo_block");
    }

    private static String id(String block) {
        return block.replaceFirst("\\[.*", "").replaceFirst("^minecraft:", "");
    }

    private static final class Tree {
        private static final byte EMPTY = 0, LEAF = 1, TRUNK = 2, BRANCH_X = 3, BRANCH_Y = 4, BRANCH_Z = 5;

        private final int sx, sy, sz, cx, cz;
        private final List<String> wood = new ArrayList<>();
        private final List<String> leaves = new ArrayList<>();
        private final Random random;
        private final Noise noise;
        private final byte[] grid;

        Tree(int sx, int sy, int sz, List<String> blocks, Random random, Noise noise) {
            this.sx = sx;
            this.sy = sy;
            this.sz = sz;
            cx = (sx - 1) / 2;
            cz = (sz - 1) / 2;
            this.random = random;
            this.noise = noise;
            for (String block : blocks) {
                (isTrunk(block) ? wood : leaves).add(block);
            }
            if (wood.isEmpty()) {
                wood.add("oak_log");
            }
            grid = new byte[sx * sy * sz];
        }

        void grow(Part.Shape shape, Out out) throws BuildException {
            if (leaves.isEmpty()) {
                dead();
            } else if (shape == Part.Shape.PINE) {
                pine();
            } else if (shape == Part.Shape.PALM) {
                palm();
            } else {
                broadleaf();
            }
            emit(out);
        }

        private int thickness() {
            if (Math.min(sx, sz) < 5 || sy < 12) {
                return 1;
            }
            return sy < 22 || Math.min(sx, sz) < 9 ? 2 : 3 + (sy - 22) / 24;
        }

        /** A leaning trunk up to height top; the lean grows with height, so it reads as one curve. */
        private void trunk(int top, double leanX, double leanZ, int width) {
            for (int y = 0; y <= top; y++) {
                double t = top == 0 ? 0 : (double) y / top;
                // The upper third of a thick trunk is one block thinner.
                int w = width > 1 && t > 0.65 ? width - 1 : width;
                disc((int) Math.round(cx + leanX * t * t), y, (int) Math.round(cz + leanZ * t * t), w);
            }
            if (width < 2) {
                return;
            }
            // Roots: stubs of uneven height against the foot of the trunk.
            int before = (width - 1) / 2, after = width / 2;
            for (int along = -before; along <= after; along++) {
                int[][] sides = {{cx - before - 1, cz + along}, {cx + after + 1, cz + along},
                        {cx + along, cz - before - 1}, {cx + along, cz + after + 1}};
                for (int[] side : sides) {
                    int height = random.nextInt(width + 1);
                    for (int y = 0; y < Math.min(height, top); y++) {
                        set(side[0], y, side[1], TRUNK);
                    }
                }
            }
        }

        private void disc(int x, int y, int z, int width) {
            int from = -(width - 1) / 2, to = width / 2;
            double middle = (from + to) / 2.0, limit = width * width / 4.0 + (width > 2 ? 0.3 : 0.5);
            for (int i = from; i <= to; i++) {
                for (int k = from; k <= to; k++) {
                    if ((i - middle) * (i - middle) + (k - middle) * (k - middle) <= limit) {
                        set(x + i, y, z + k, TRUNK);
                    }
                }
            }
        }

        private void broadleaf() {
            boolean tall = sy >= 10 && Math.min(sx, sz) >= 7;
            double angle = random.nextDouble() * Math.PI * 2;
            double lean = tall ? Math.min(Math.min(sx, sz) / 10.0, sy / 8.0) : 0;
            double leanX = Math.cos(angle) * lean, leanZ = Math.sin(angle) * lean;
            int top = Math.max(0, (int) Math.round((sy - 1) * 0.68));
            trunk(top, leanX, leanZ, thickness());

            double rx = Math.max(1.5, sx * 0.23), ry = Math.max(1.3, sy * 0.15), rz = Math.max(1.5, sz * 0.23);
            int count = 5 + (Math.min(sx, sz) >= 13 ? 2 : 0) + random.nextInt(2);
            double first = random.nextDouble() * Math.PI * 2;
            List<double[]> clumps = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                double a = first + (i + random.nextDouble() * 0.6 - 0.3) * Math.PI * 2 / count;
                double size = 0.8 + random.nextDouble() * 0.35;
                double reach = 0.75 + random.nextDouble() * 0.3;
                double t = 0.5 + random.nextDouble() * 0.35;
                double x = (sx - 1) / 2.0 + Math.cos(a) * Math.max(0, sx / 2.0 - rx * size) * reach;
                double z = (sz - 1) / 2.0 + Math.sin(a) * Math.max(0, sz / 2.0 - rz * size) * reach;
                // Alternating tiers keep the crown from becoming a flat ring of clumps.
                double y = (sy - 1) * (i % 2 == 0 ? 0.55 : 0.7) + random.nextDouble() * sy * 0.07;
                int from = (int) Math.round(top * Math.min(t, (y - 1) / Math.max(1, top)));
                from = Math.max(0, from);
                double f = top == 0 ? 0 : (double) from / top;
                branch((int) Math.round(cx + leanX * f * f), from, (int) Math.round(cz + leanZ * f * f),
                        (int) Math.round(x), (int) Math.round(y), (int) Math.round(z));
                clumps.add(new double[]{x, y, z, rx * size, ry * size, rz * size});
            }
            clumps.add(new double[]{cx + leanX, sy - 0.6 - ry, cz + leanZ, rx * 1.2, ry * 1.1, rz * 1.2});
            clumps.add(new double[]{cx + leanX / 2, (sy - 1) * 0.65, cz + leanZ / 2, rx * 1.1, ry, rz * 1.1});
            for (double[] clump : clumps) {
                clump(clump);
            }
        }

        /** A rough, flat-bottomed ball of leaves: {x, y, z, radiusX, radiusY, radiusZ}. */
        private void clump(double[] c) {
            for (int y = Math.max(1, (int) (c[1] - c[4])); y <= Math.min(sy - 1, (int) Math.ceil(c[1] + c[4] * 1.2)); y++) {
                for (int z = Math.max(0, (int) (c[2] - c[5] * 1.2)); z <= Math.min(sz - 1, (int) Math.ceil(c[2] + c[5] * 1.2)); z++) {
                    for (int x = Math.max(0, (int) (c[0] - c[3] * 1.2)); x <= Math.min(sx - 1, (int) Math.ceil(c[0] + c[3] * 1.2)); x++) {
                        double a = (x - c[0]) / c[3], b = (y - c[1]) / c[4], d = (z - c[2]) / c[5];
                        if (b < 0) {
                            b *= 1.4;
                        }
                        double r = Math.sqrt(a * a + b * b + d * d);
                        double edge = 0.45 + 1.1 * noise.at(x * 0.45, y * 0.45, z * 0.45);
                        boolean gap = r > 0.65 && noise.at(x * 0.8 + 31, y * 0.8, z * 0.8) > 0.74;
                        if (r <= edge && !gap && grid[index(x, y, z)] == EMPTY) {
                            set(x, y, z, LEAF);
                        }
                    }
                }
            }
        }

        private void pine() {
            // Pines stay slimmer than broadleaves, or the upper rings disappear into the trunk.
            int width = sy < 22 || Math.min(sx, sz) < 11 ? 1 : Math.min(thickness(), 3);
            trunk(Math.max(0, sy - 3), 0, 0, width);
            int bare = sy < 5 ? 1 : Math.max(2, (int) Math.round(sy * 0.15));
            int period = sy >= 20 ? 3 : 2;
            double midX = cx + (width % 2 == 0 ? 0.5 : 0), midZ = cz + (width % 2 == 0 ? 0.5 : 0);
            double halfX = Math.min(midX, sx - 1 - midX), halfZ = Math.min(midZ, sz - 1 - midZ);
            for (int y = bare; y < sy - 1; y++) {
                double f = (double) (sy - 1 - y) / Math.max(1, sy - 1 - bare);
                int step = (y - bare) % period;
                double ring = step == 0 ? 1 : step == 1 && period == 3 ? 0.72 : 0.5;
                double rx = halfX * f * ring, rz = halfZ * f * ring;
                // Wide rings near the tip must not vanish into the trunk.
                double least = step == 0 || y == sy - 2 ? width / 2.0 + 0.5 : width / 2.0 - 0.5;
                rx = Math.max(rx, Math.min(least, halfX));
                rz = Math.max(rz, Math.min(least, halfZ));
                for (int z = 0; z < sz; z++) {
                    for (int x = 0; x < sx; x++) {
                        double a = (x - midX) / (rx + 0.45), b = (z - midZ) / (rz + 0.45);
                        double ragged = 0.9 + 0.3 * noise.at(x * 0.9, y * 0.9, z * 0.9);
                        if (a * a + b * b <= ragged * ragged && grid[index(x, y, z)] == EMPTY) {
                            set(x, y, z, LEAF);
                        }
                    }
                }
            }
            leaf(cx, sy - 2, cz);
            leaf(cx, sy - 1, cz);
        }

        private void palm() {
            int rise = Math.max(1, (int) Math.round(sy * 0.12));
            int top = Math.max(0, sy - 2 - rise);
            double angle = random.nextDouble() * Math.PI * 2;
            double lean = top == 0 ? 0 : Math.min(Math.min(sx, sz) / 6.0, sy / 5.0);
            double leanX = Math.cos(angle) * lean, leanZ = Math.sin(angle) * lean;
            trunk(top, leanX, leanZ, sy >= 24 && Math.min(sx, sz) >= 9 ? 2 : 1);
            int x = Math.clamp(Math.round(cx + leanX), 0, sx - 1), z = Math.clamp(Math.round(cz + leanZ), 0, sz - 1);
            int crown = Math.min(sy - 1, top + 1);
            if (sy < 2) {
                return;
            }
            set(x, crown, z, LEAF);
            // A tuft over the trunk hides where the fronds meet.
            leaf(x, crown + 1, z);
            for (int side = -1; side <= 1; side += 2) {
                leaf(x + side, crown, z);
                leaf(x, crown, z + side);
            }

            int count = Math.min(sx, sz) < 13 ? 6 : 7 + random.nextInt(2);
            double first = random.nextDouble() * Math.PI * 2;
            double longest = Math.max(sx, sz) * 0.55;
            for (int i = 0; i < count; i++) {
                double a = first + (i + random.nextDouble() * 0.3 - 0.15) * Math.PI * 2 / count;
                double dx = Math.cos(a), dz = Math.sin(a);
                double reach = Math.min(longest, Math.min(room(x, dx, sx), room(z, dz, sz)))
                        * (0.85 + random.nextDouble() * 0.15);
                double droop = Math.max(1, sy * (0.16 + random.nextDouble() * 0.08));
                double lift = rise * (0.6 + random.nextDouble() * 0.7);
                int[] at = {x, crown, z};
                int steps = (int) Math.ceil(reach * 2);
                for (int s = 1; s <= steps; s++) {
                    double t = (double) s / steps;
                    int nx = (int) Math.round(x + dx * reach * t), nz = (int) Math.round(z + dz * reach * t);
                    int ny = (int) Math.round(crown + lift * 4 * t * (1 - t) - droop * t * t);
                    walk(at, nx, Math.clamp(ny, 0, sy - 1), nz);
                    // Leaflets widen the middle of long fronds.
                    if (reach >= 8 && t > 0.25 && t < 0.65) {
                        boolean alongX = Math.abs(dx) > Math.abs(dz);
                        for (int side = -1; side <= 1; side += 2) {
                            leaf(at[0] + (alongX ? 0 : side), at[1], at[2] + (alongX ? side : 0));
                        }
                    }
                }
            }
        }

        private static double room(int from, double direction, int size) {
            if (Math.abs(direction) < 1e-6) {
                return Double.MAX_VALUE;
            }
            return (direction > 0 ? size - 1 - from : from) / Math.abs(direction);
        }

        /** Lays leaves face to face from at to the target, moving at onto it. */
        private void walk(int[] at, int x, int y, int z) {
            int[] to = {x, y, z};
            // Sideways before down, so a drooping tip hangs below the end of the frond.
            for (int axis : new int[]{0, 2, 1}) {
                while (at[axis] != to[axis]) {
                    at[axis] += Integer.signum(to[axis] - at[axis]);
                    leaf(at[0], at[1], at[2]);
                }
            }
        }

        private void leaf(int x, int y, int z) {
            if (x >= 0 && y >= 0 && z >= 0 && x < sx && y < sy && z < sz && grid[index(x, y, z)] == EMPTY) {
                set(x, y, z, LEAF);
            }
        }

        private void dead() {
            int top = (int) Math.round((sy - 1) * 0.68);
            double angle = random.nextDouble() * Math.PI * 2;
            double lean = sy >= 10 ? Math.min(Math.min(sx, sz) / 10.0, sy / 8.0) : 0;
            double leanX = Math.cos(angle) * lean, leanZ = Math.sin(angle) * lean;
            trunk(top, leanX, leanZ, Math.min(thickness(), 3));
            int count = 4 + random.nextInt(3);
            double first = random.nextDouble() * Math.PI * 2;
            for (int i = 0; i < count; i++) {
                double a = first + (i + random.nextDouble() * 0.5) * Math.PI * 2 / count;
                double f = 0.4 + 0.55 * i / count;
                int from = (int) Math.round(top * f);
                double reach = 0.55 + random.nextDouble() * 0.45;
                int x = (int) Math.round(cx + leanX * f * f), z = (int) Math.round(cz + leanZ * f * f);
                int endX = (int) Math.round(cx + Math.cos(a) * sx / 2.0 * reach);
                int endZ = (int) Math.round(cz + Math.sin(a) * sz / 2.0 * reach);
                int endY = Math.min(sy - 1, from + (int) Math.round(sy * (0.15 + random.nextDouble() * 0.2)));
                int[] mid = branch(x, from, z, endX, endY, endZ);
                int fork = random.nextBoolean() ? 1 : -1;
                branch(mid[0], mid[1], mid[2],
                        mid[0] + fork * (int) Math.round(-Math.sin(a) * sx * 0.18),
                        mid[1] + Math.max(1, sy / 7),
                        mid[2] + fork * (int) Math.round(Math.cos(a) * sz * 0.18));
            }
            branch((int) Math.round(cx + leanX), top, (int) Math.round(cz + leanZ),
                    (int) Math.round(cx + leanX) + random.nextInt(5) - 2, sy - 1 - random.nextInt(sy / 8 + 1), (int) Math.round(cz + leanZ));
        }

        /** A limb that sweeps outward first and then turns up; returns its middle, for forking. */
        private int[] branch(int x, int y, int z, int endX, int endY, int endZ) {
            x = Math.clamp(x, 0, sx - 1);
            y = Math.clamp(y, 0, sy - 1);
            z = Math.clamp(z, 0, sz - 1);
            int dx = Math.clamp(endX, 0, sx - 1) - x, dy = Math.clamp(endY, 0, sy - 1) - y, dz = Math.clamp(endZ, 0, sz - 1) - z;
            int across = Math.max(Math.abs(dx), Math.abs(dz));
            byte axis = Math.abs(dy) > across ? BRANCH_Y : Math.abs(dx) >= Math.abs(dz) ? BRANCH_X : BRANCH_Z;
            int steps = Math.max(across, Math.abs(dy));
            int[] middle = {x, y, z};
            int last = y;
            // shortcut: limbs are one block thick even on giant trees; thicken them if huge builds look spindly.
            for (int s = 0; s <= steps; s++) {
                double t = steps == 0 ? 0 : (double) s / steps;
                int nx = x + (int) Math.round(dx * t), nz = z + (int) Math.round(dz * t);
                int ny = y + (int) Math.round(dy * t * (0.5 + 0.5 * t));
                // The curve can climb two blocks in one step, so close the gap below.
                for (int gap = last + 1; gap < ny; gap++) {
                    set(nx, gap, nz, axis);
                }
                set(nx, ny, nz, axis);
                last = ny;
                if (s == steps / 2) {
                    middle = new int[]{nx, ny, nz};
                }
            }
            return middle;
        }

        private int index(int x, int y, int z) {
            return (y * sz + z) * sx + x;
        }

        private void set(int x, int y, int z, byte value) {
            if (x < 0 || y < 0 || z < 0 || x >= sx || y >= sy || z >= sz) {
                return;
            }
            int cell = index(x, y, z);
            if (grid[cell] != TRUNK) {
                grid[cell] = value;
            }
        }

        private void emit(Out out) throws BuildException {
            // Only leaves reachable face to face from wood are kept, so none float.
            boolean[] held = new boolean[grid.length];
            Cells queue = new Cells();
            for (int cell = 0; cell < grid.length; cell++) {
                if (grid[cell] >= TRUNK) {
                    held[cell] = true;
                    queue.add(cell);
                }
            }
            Visit spread = (x, y, z) -> {
                int next = index(x, y, z);
                if (!held[next] && grid[next] == LEAF) {
                    held[next] = true;
                    queue.add(next);
                }
            };
            for (int head = 0; head < queue.size; head++) {
                neighbours(queue.items[head], sx, sy, sz, spread);
            }
            for (int y = 0; y < sy; y++) {
                for (int z = 0; z < sz; z++) {
                    for (int x = 0; x < sx; x++) {
                        int cell = index(x, y, z);
                        if (held[cell]) {
                            out.accept(x, y, z, block(grid[cell]));
                        }
                    }
                }
            }
        }

        private String block(byte value) {
            List<String> from = value == LEAF ? leaves : wood;
            String block = from.get(random.nextInt(from.size()));
            if (value < BRANCH_X || block.indexOf('[') >= 0) {
                return block;
            }
            String id = id(block);
            // Mushroom stems end in _stem but have no axis.
            if (id.equals("bamboo_block") || id.equals("mushroom_stem")) {
                return block;
            }
            return block + "[axis=" + (value == BRANCH_X ? "x" : value == BRANCH_Y ? "y" : "z") + "]";
        }
    }
}
