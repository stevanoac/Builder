package dev.stevanoac.builder.command;

import dev.stevanoac.builder.chat.Chat;
import dev.stevanoac.builder.design.Blueprint;
import dev.stevanoac.builder.storage.Placed;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** A design that isn't placed yet, with a box of glowing beams where it would go. Only its player sees it. */
final class Outline {

    private static final Color COLOR = Color.fromRGB(Chat.INFO.value());
    /** Players stop receiving entities that are too far away, so the beams are kept within this many blocks of them. */
    private static final int REACH = 48;

    final Placed build;
    private final JavaPlugin plugin;
    private final UUID player;
    private final List<BlockDisplay> beams = new ArrayList<>();
    private final BukkitTask timer;

    Outline(JavaPlugin plugin, UUID player, Placed build) {
        this.build = build;
        this.plugin = plugin;
        this.player = player;
        timer = Bukkit.getScheduler().runTaskTimer(plugin, this::show, 0, 10);
    }

    void end() {
        timer.cancel();
        clear();
    }

    private void clear() {
        beams.forEach(BlockDisplay::remove);
        beams.clear();
    }

    private void show() {
        // Looked up every time, so it comes back when the player rejoins.
        Player online = Bukkit.getPlayer(player);
        if (online == null || !online.getWorld().getUID().equals(build.world())) {
            clear();
            return;
        }
        Location near = online.getLocation();
        near.setRotation(0, 0);
        if (beams.isEmpty() || !beams.stream().allMatch(BlockDisplay::isValid)
                || beams.getFirst().getLocation().distanceSquared(near) > REACH * REACH) {
            clear();
            draw(online, near);
        }
    }

    /** All beams stand at {@code near} and are only drawn at the box, so the box shows from any distance. */
    private void draw(Player online, Location near) {
        for (Beam beam : beams(build.design().blueprint().bounds())) {
            Vector3f from = new Vector3f((float) (build.x() + beam.from.x - near.getX()),
                    (float) (build.y() + beam.from.y - near.getY()), (float) (build.z() + beam.from.z - near.getZ()));
            beams.add(near.getWorld().spawn(near, BlockDisplay.class, display -> {
                display.setVisibleByDefault(false);
                display.setPersistent(false);
                display.setBlock(Material.LIGHT_BLUE_CONCRETE.createBlockData());
                display.setBrightness(new Display.Brightness(15, 15));
                display.setGlowing(true);
                display.setGlowColorOverride(COLOR);
                display.setViewRange(4);
                display.setTransformation(new Transformation(from, new Quaternionf(), beam.size, new Quaternionf()));
            }));
            online.showEntity(plugin, beams.getLast());
        }
    }

    /** An edge of the box: its lowest corner and how far it reaches from there. */
    record Beam(Vector3f from, Vector3f size) {
    }

    static List<Beam> beams(Blueprint.Bounds box) {
        int[] low = {box.minX(), box.minY(), box.minZ()}, size = {box.sizeX(), box.sizeY(), box.sizeZ()};
        // Bigger boxes are looked at from further away.
        float thick = Math.clamp(Math.max(size[0], Math.max(size[1], size[2])) / 100f, 0.1f, 0.75f);
        List<Beam> beams = new ArrayList<>();
        for (int along = 0; along < 3; along++) {
            int one = (along + 1) % 3, other = (along + 2) % 3;
            for (int edge = 0; edge < 4; edge++) {
                float[] from = {low[0] - thick / 2, low[1] - thick / 2, low[2] - thick / 2}, reach = {thick, thick, thick};
                from[one] += (edge & 1) * size[one];
                from[other] += (edge >> 1) * size[other];
                reach[along] += size[along];
                beams.add(new Beam(new Vector3f(from), new Vector3f(reach)));
            }
        }
        return beams;
    }
}
