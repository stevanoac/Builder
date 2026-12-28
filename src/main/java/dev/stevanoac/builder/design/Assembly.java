package dev.stevanoac.builder.design;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;

/** Puts each part's copies into the build, moving trees, rocks and objects onto generated ground. */
final class Assembly {

    /** Where one copy goes: turned around the middle of the build, then flipped. */
    private record Copy(boolean flipX, boolean flipZ, int turns) {}

    private static final Copy ORIGINAL = new Copy(false, false, 0);
    private static final Copy FLIP_X = new Copy(true, false, 0);
    private static final Copy FLIP_Z = new Copy(false, true, 0);

    enum Copies {
        NONE(ORIGINAL),
        MIRROR_X(ORIGINAL, FLIP_X),
        MIRROR_Z(ORIGINAL, FLIP_Z),
        MIRROR_BOTH(ORIGINAL, FLIP_X, FLIP_Z, new Copy(true, true, 0)),
        TURN_2(ORIGINAL, new Copy(false, false, 2)),
        TURN_4(ORIGINAL, new Copy(false, false, 1), new Copy(false, false, 2), new Copy(false, false, 3));

        private final List<Copy> list;

        Copies(Copy... copies) {
            list = List.of(copies);
        }

        int count() {
            return list.size();
        }

        boolean movesAlongX() {
            return list.stream().anyMatch(copy -> copy.flipX || copy.turns != 0);
        }

        boolean movesAlongZ() {
            return list.stream().anyMatch(copy -> copy.flipZ || copy.turns != 0);
        }
    }

    private record Position(int x, int y, int z) {}

    private record Column(int x, int z) {}

    private final int sizeX, sizeZ;
    private final LinkedHashMap<Position, Blueprint.Voxel> voxels = new LinkedHashMap<>();
    // Highest generated ground block per column, gone once a basic shape covers the column.
    private final HashMap<Column, Integer> ground = new HashMap<>();
    private int groundTop = -1;

    Assembly(int sizeX, int sizeZ) {
        this.sizeX = sizeX;
        this.sizeZ = sizeZ;
    }

    List<Blueprint.Voxel> voxels() {
        return List.copyOf(voxels.values());
    }

    void add(Part part, List<Blueprint.Voxel> cells, Copies copies) {
        boolean isGround = part.shape() == Part.Shape.HILL || part.shape() == Part.Shape.TERRAIN;
        boolean isBasic = part.shape().compareTo(Part.Shape.LINE) <= 0;
        int lowest = cells.stream().mapToInt(Blueprint.Voxel::y).min().orElse(0);
        // Originals go in first and are never replaced by their own copies.
        LinkedHashMap<Position, Blueprint.Voxel> placed = new LinkedHashMap<>();
        for (Copy copy : copies.list) {
            List<Blueprint.Voxel> moved = cells.stream().map(cell -> move(cell, copy)).toList();
            int lift = lift(part, copy, moved, lowest);
            for (Blueprint.Voxel v : moved) {
                placed.putIfAbsent(new Position(v.x(), v.y() + lift, v.z()),
                        new Blueprint.Voxel(v.x(), v.y() + lift, v.z(), v.block(), v.flipX(), v.flipZ(), v.turns(), v.instead()));
            }
        }
        placed.forEach((at, v) -> {
            voxels.putLast(at, v);
            if (v.block().replaceFirst("\\[.*", "").endsWith("air")) {
                return;
            }
            if (isGround) {
                ground.merge(new Column(at.x, at.z), at.y, Math::max);
            } else if (isBasic) {
                ground.remove(new Column(at.x, at.z));
            }
        });
        if (isGround) {
            groundTop = Math.max(groundTop, Math.max(part.y1(), part.y2()));
        }
    }

    private Blueprint.Voxel move(Blueprint.Voxel cell, Copy copy) {
        int x = cell.x(), z = cell.z();
        // Quarter turns only happen on square builds.
        int turnedX = switch (copy.turns) {
            case 1 -> sizeZ - 1 - z;
            case 2 -> sizeX - 1 - x;
            case 3 -> z;
            default -> x;
        };
        int turnedZ = switch (copy.turns) {
            case 1 -> x;
            case 2 -> sizeZ - 1 - z;
            case 3 -> sizeX - 1 - x;
            default -> z;
        };
        return new Blueprint.Voxel(copy.flipX ? sizeX - 1 - turnedX : turnedX, cell.y(),
                copy.flipZ ? sizeZ - 1 - turnedZ : turnedZ, cell.block(),
                copy.flipX, copy.flipZ, (cell.turns() + copy.turns) % 4, cell.instead());
    }

    /** How far this copy moves up or down to stand on the ground. */
    private int lift(Part part, Copy copy, List<Blueprint.Voxel> moved, int lowest) {
        if (lowest > groundTop + 1) {
            return 0;
        }
        return switch (part.shape()) {
            case TREE, PINE, PALM -> {
                Blueprint.Voxel centre = move(new Blueprint.Voxel((part.x1() + part.x2()) / 2, 0,
                        (part.z1() + part.z2()) / 2, "", false, false, 0), copy);
                Integer top = ground.get(new Column(centre.x(), centre.z()));
                yield top == null ? 0 : top + 1 - lowest;
            }
            case ROCK, OBJECT -> {
                // The lowest ground underneath, so nothing hangs in the air; rocks sink one further.
                int sink = part.shape() == Part.Shape.ROCK ? 1 : 0;
                yield moved.stream().filter(v -> v.y() == lowest)
                        .map(v -> ground.get(new Column(v.x(), v.z())))
                        .filter(top -> top != null)
                        .mapToInt(Integer::intValue).min().stream()
                        .map(top -> top + 1 - sink - lowest).findFirst().orElse(0);
            }
            default -> 0;
        };
    }
}
