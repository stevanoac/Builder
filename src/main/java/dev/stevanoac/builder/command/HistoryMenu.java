package dev.stevanoac.builder.command;

import dev.stevanoac.builder.chat.Chat;
import dev.stevanoac.builder.design.Blueprint;
import dev.stevanoac.builder.storage.Placed;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/** /build history: the player's last builds, to go to or to build again without the AI. */
final class HistoryMenu {

    private static final int ROW = 9, GAP = 3;
    /** How far above or below the bottom of a build to look for a place to stand. */
    private static final int REACH = 16;
    private static final Set<Material> HARMFUL = EnumSet.of(Material.FIRE, Material.SOUL_FIRE, Material.CAMPFIRE, Material.SOUL_CAMPFIRE,
            Material.MAGMA_BLOCK, Material.CACTUS, Material.SWEET_BERRY_BUSH, Material.WITHER_ROSE, Material.POWDER_SNOW, Material.POINTED_DRIPSTONE,
            Material.COBWEB, Material.NETHER_PORTAL, Material.END_PORTAL, Material.END_GATEWAY);
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm", Locale.US);

    private final Function<UUID, List<Placed>> builds;
    private final BiConsumer<Player, Placed> again;

    HistoryMenu(Function<UUID, List<Placed>> builds, BiConsumer<Player, Placed> again) {
        this.builds = builds;
        this.again = again;
    }

    void open(Player player) {
        List<Placed> newestFirst = builds.apply(player.getUniqueId());
        if (newestFirst.isEmpty()) {
            Chat.info(player, "Nothing built yet.");
            return;
        }
        ChestWindow window = new ChestWindow((newestFirst.size() + ROW - 1) / ROW * ROW, Component.text("Your Builds"), null);
        boolean improved = false;
        for (int i = 0; i < newestFirst.size(); i++) {
            Placed build = newestFirst.get(i);
            window.put(i, item(build, improved), click -> {
                player.closeInventory();
                if (!player.hasPermission("builder.build")) {
                    Chat.error(player, "You don't have permission to do that.");
                } else if (click.isRightClick()) {
                    again.accept(player, build);
                } else {
                    teleport(player, build);
                }
            });
            improved = build.improves();
        }
        window.open(player);
    }

    private static org.bukkit.inventory.ItemStack item(Placed build, boolean improved) {
        Blueprint blueprint = build.design().blueprint();
        String model = build.design().model();
        List<Component> lines = new ArrayList<>(ChestWindow.wrapped(build.idea().description().lines().findFirst().orElse("")));
        if (lines.size() > 3) {
            lines.subList(3, lines.size()).clear();
            lines.add(Component.text("…"));
        }
        if (improved) {
            lines.add(Component.text("An earlier version, improved since."));
        }
        lines.addAll(List.of(Component.empty(),
                ChestWindow.value("Model", model == null ? Component.text("Unknown", NamedTextColor.GRAY) : Chat.model(model, Chat.GO)),
                ChestWindow.value("Built", build.placed() == 0 ? Component.text("Unknown", NamedTextColor.GRAY)
                        : Component.text(DATE.format(Instant.ofEpochMilli(build.placed()).atZone(ZoneId.systemDefault())), Chat.GO)),
                ChestWindow.value("Size", Component.text(blueprint.bounds().size(), Chat.GO)),
                Component.empty(),
                ChestWindow.hint("Left Click", "Teleport"), ChestWindow.hint("Right Click", "Build Again Here")));
        return ChestWindow.named(BlockMenu.icon(mostUsed(blueprint)), Component.text(blueprint.name(), Chat.INFO), lines.toArray(Component[]::new));
    }

    /** Judged by about 500 blocks, because a build can have a hundred thousand. */
    private static String mostUsed(Blueprint blueprint) {
        List<Blueprint.Voxel> voxels = blueprint.voxels();
        int step = Math.max(1, voxels.size() / 500);
        return IntStream.iterate(0, i -> i < voxels.size(), i -> i + step).mapToObj(i -> voxels.get(i).block())
                .collect(Collectors.groupingBy(block -> block, Collectors.counting())).entrySet().stream()
                .max(Comparator.comparingLong(Map.Entry::getValue)).map(Map.Entry::getKey).orElse("stone");
    }

    private static void teleport(Player player, Placed build) {
        World world = Bukkit.getWorld(build.world());
        if (world == null) {
            Chat.error(player, "The world this build is in isn't loaded.");
            return;
        }
        Blueprint.Bounds box = build.design().blueprint().bounds();
        int west = build.x() + box.minX(), east = build.x() + box.maxX(), north = build.z() + box.minZ(), south = build.z() + box.maxZ();
        int bottom = build.y() + box.minY(), middleX = (west + east) / 2, middleZ = (north + south) / 2;
        int[][] sides = {{middleX, south + GAP}, {middleX, north - GAP}, {east + GAP, middleZ}, {west - GAP, middleZ}};
        for (int i = 0; i <= 2 * REACH; i++) {
            // The height it was built from first, then further and further from it.
            int y = bottom + (i % 2 == 0 ? -i / 2 : (i + 1) / 2);
            for (int[] side : sides) {
                if (safe(world, side[0], y, side[1])) {
                    Location to = new Location(world, side[0] + 0.5, y, side[1] + 0.5);
                    to.setDirection(new Location(world, middleX + 0.5, y, middleZ + 0.5).subtract(to).toVector());
                    player.teleport(to);
                    Chat.success(player, "You're at \"" + build.design().blueprint().name() + "\".");
                    return;
                }
            }
        }
        Chat.error(player, "There's no safe place to stand next to it. It's at " + middleX + " " + bottom + " " + middleZ + ".");
    }

    private static boolean safe(World world, int x, int y, int z) {
        if (y <= world.getMinHeight() || y + 1 >= world.getMaxHeight()) {
            return false;
        }
        Block feet = world.getBlockAt(x, y, z), head = world.getBlockAt(x, y + 1, z);
        return free(feet) && free(head) && world.getBlockAt(x, y - 1, z).isSolid() && !HARMFUL.contains(world.getBlockAt(x, y - 1, z).getType());
    }

    private static boolean free(Block block) {
        return block.isPassable() && !block.isLiquid() && !HARMFUL.contains(block.getType());
    }
}
