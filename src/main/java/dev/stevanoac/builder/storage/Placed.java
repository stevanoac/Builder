package dev.stevanoac.builder.storage;

import dev.stevanoac.builder.design.Blueprint;

import java.util.List;
import java.util.UUID;

/**
 * A build in the world, as plain data so it can be kept on disk. x, y and z are added to the design's coordinates.
 * {@code improves} means it took the place of the build before it. {@code before} has the block that was at each
 * voxel's position, with its contents, in the same order as the voxels.
 */
public record Placed(UUID world, boolean improves, Idea idea, Design design, int x, int y, int z, List<String> before) {

    /** What the player asked for. {@code reference} is a folder name, or null. */
    public record Idea(String description, String reference) {}

    /** The model's answer and what it became. */
    public record Design(String json, Blueprint blueprint) {}
}
