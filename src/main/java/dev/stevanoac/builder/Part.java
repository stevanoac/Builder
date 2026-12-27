package dev.stevanoac.builder;

/** The cells of one shape between two corners. */
record Part(Shape shape, Direction direction, boolean hollow, int x1, int y1, int z1, int x2, int y2, int z2) {

    enum Shape { BOX, SPHERE, DOME, CYLINDER, CONE, PYRAMID, RAMP, LINE }

    enum Direction {
        UP(1, true), DOWN(1, false), NORTH(2, false), SOUTH(2, true), EAST(0, true), WEST(0, false);

        private final int axis;
        private final boolean positive;

        Direction(int axis, boolean positive) {
            this.axis = axis;
            this.positive = positive;
        }
    }

    interface Cells {
        void accept(int x, int y, int z) throws BuildException;
    }

    // Keeps cells that sit exactly on a surface from being lost to rounding.
    private static final double EPSILON = 1e-9;

    /** How many cells {@link #forEachCell} looks at. */
    long scanned() {
        if (shape == Shape.LINE) {
            return steps() + 1L;
        }
        return (long) (Math.abs(x2 - x1) + 1) * (Math.abs(y2 - y1) + 1) * (Math.abs(z2 - z1) + 1);
    }

    void forEachCell(Cells cells) throws BuildException {
        if (shape == Shape.LINE) {
            int n = steps();
            for (int t = 0; t <= n; t++) {
                cells.accept(point(x1, x2, t, n), point(y1, y2, t, n), point(z1, z2, t, n));
            }
            return;
        }
        int x = Math.min(x1, x2), y = Math.min(y1, y2), z = Math.min(z1, z2);
        int[] size = {Math.abs(x2 - x1) + 1, Math.abs(y2 - y1) + 1, Math.abs(z2 - z1) + 1};
        for (int j = 0; j < size[1]; j++) {
            for (int k = 0; k < size[2]; k++) {
                for (int i = 0; i < size[0]; i++) {
                    int[] cell = {i, j, k};
                    if (contains(cell, size) && (!hollow || onSurface(cell, size))) {
                        cells.accept(x + i, y + j, z + k);
                    }
                }
            }
        }
    }

    private int steps() {
        return Math.max(Math.abs(x2 - x1), Math.max(Math.abs(y2 - y1), Math.abs(z2 - z1)));
    }

    private static int point(int from, int to, int t, int n) {
        return n == 0 ? from : from + (int) Math.floorDiv(2L * (to - from) * t + n, 2L * n);
    }

    private boolean onSurface(int[] cell, int[] size) {
        if (shape == Shape.RAMP) {
            int i = along(cell, size);
            return cell[1] >= Math.min(rampTop(i, size), rampTop(i - 1, size) + 1);
        }
        for (int axis = 0; axis < 3; axis++) {
            for (int step = -1; step <= 1; step += 2) {
                int[] next = cell.clone();
                next[axis] += step;
                if (next[axis] < 0 || next[axis] >= size[axis] || !contains(next, size)) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean contains(int[] cell, int[] size) {
        if (shape == Shape.BOX) {
            return true;
        }
        if (shape == Shape.RAMP) {
            return cell[1] <= rampTop(along(cell, size), size);
        }
        int axis = direction.axis;
        int first = axis == 0 ? 1 : 0, second = axis == 2 ? 1 : 2;
        double a = normalised(cell[first], size[first]), b = normalised(cell[second], size[second]);
        int n = size[axis];
        if (shape == Shape.SPHERE) {
            double c = normalised(cell[axis], n);
            return a * a + b * b + c * c <= 1 + EPSILON;
        }
        if (shape == Shape.CYLINDER) {
            return a * a + b * b <= 1 + EPSILON;
        }
        int k = along(cell, size);
        if (shape == Shape.DOME) {
            double t = (k + 0.5) / n;
            return a * a + b * b + t * t <= 1 + EPSILON;
        }
        // Never shrink below the most central cell, or the tip of an even-sized shape vanishes.
        double scale = 1 - (double) k / n;
        double a0 = size[first] % 2 == 0 ? 1.0 / size[first] : 0;
        double b0 = size[second] % 2 == 0 ? 1.0 / size[second] : 0;
        if (shape == Shape.CONE) {
            return a * a + b * b <= Math.max(scale * scale, a0 * a0 + b0 * b0) + EPSILON;
        }
        return Math.max(Math.abs(a), Math.abs(b)) <= Math.max(scale, Math.max(a0, b0)) + EPSILON;
    }

    /** Index along the direction's axis, counted from the end opposite to where it points. */
    private int along(int[] cell, int[] size) {
        int axis = direction.axis;
        return direction.positive ? cell[axis] : size[axis] - 1 - cell[axis];
    }

    private int rampTop(int i, int[] size) {
        int length = size[direction.axis];
        return (int) (((i + 1L) * size[1] + length - 1) / length) - 1;
    }

    private static double normalised(int i, int size) {
        return (2.0 * i + 1) / size - 1;
    }
}
