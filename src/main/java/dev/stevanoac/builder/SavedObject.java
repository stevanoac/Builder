package dev.stevanoac.builder;

import java.util.List;

/** One of the user's own .schem files. Cells start at 0,0,0 and leave out air. */
record SavedObject(int sizeX, int sizeY, int sizeZ, List<Cell> cells) {

    record Cell(int x, int y, int z, String block) {}
}