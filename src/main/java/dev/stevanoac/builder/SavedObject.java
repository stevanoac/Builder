package dev.stevanoac.builder;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** One of the user's own schematic files. Cells start at 0,0,0 and leave out air. */
record SavedObject(int sizeX, int sizeY, int sizeZ, List<Cell> cells) {

    record Cell(int x, int y, int z, String block) {}

    /** The size and main blocks, so a file's name doesn't have to explain what it is. */
    String summary() {
        Map<String, Long> counts = cells.stream().collect(Collectors.groupingBy(
                cell -> cell.block().replaceFirst("\\[.*", "").replaceFirst("^minecraft:", ""), Collectors.counting()));
        return sizeX + "x" + sizeY + "x" + sizeZ + ", " + counts.entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue(Comparator.reverseOrder()).thenComparing(Map.Entry.comparingByKey()))
                .limit(4)
                .map(entry -> Math.max(1, Math.round(100.0 * entry.getValue() / cells.size())) + "% " + entry.getKey())
                .collect(Collectors.joining(", "));
    }
}
