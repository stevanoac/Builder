package dev.stevanoac.builder.design;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.ToIntFunction;
import java.util.stream.Collectors;

/** One of the user's own schematic files. Cells start at 0,0,0 and leave out air. */
public record SavedObject(int sizeX, int sizeY, int sizeZ, List<Cell> cells, String description) {

    public record Cell(int x, int y, int z, String block) {}

    public SavedObject(int sizeX, int sizeY, int sizeZ, List<Cell> cells) {
        this(sizeX, sizeY, sizeZ, cells, "");
    }

    public SavedObject describedAs(String description) {
        return new SavedObject(sizeX, sizeY, sizeZ, cells, description);
    }

    /** The two corner views, which together show all four sides. */
    public List<byte[]> drawings(ToIntFunction<String> colour) {
        return Picture.views(cells.stream()
                .map(cell -> new Blueprint.Voxel(cell.x(), cell.y(), cell.z(), cell.block(), false, false, 0))
                .toList(), colour).subList(0, 2);
    }

    /** The size and main blocks, so a file's name doesn't have to explain what it is. */
    public String summary() {
        Map<String, Long> counts = cells.stream().collect(Collectors.groupingBy(
                cell -> cell.block().replaceFirst("\\[.*", "").replaceFirst("^minecraft:", ""), Collectors.counting()));
        return sizeX + "x" + sizeY + "x" + sizeZ + ", " + counts.entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue(Comparator.reverseOrder()).thenComparing(Map.Entry.comparingByKey()))
                .limit(4)
                .map(entry -> Math.max(1, Math.round(100.0 * entry.getValue() / cells.size())) + "% " + entry.getKey())
                .collect(Collectors.joining(", "));
    }
}
