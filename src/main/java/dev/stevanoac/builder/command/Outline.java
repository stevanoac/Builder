package dev.stevanoac.builder.command;

import dev.stevanoac.builder.chat.Chat;
import dev.stevanoac.builder.design.Blueprint;
import dev.stevanoac.builder.storage.Placed;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Particle;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** A design that isn't placed yet, with a box of particles where it would go. Only its player sees it. */
final class Outline {

    private static final Particle.DustOptions DUST = new Particle.DustOptions(Color.fromRGB(Chat.INFO.value()), 1.5f);
    /** Keeps big boxes from flooding the player with particles. */
    private static final int MOST_PER_EDGE = 48;

    final Placed build;
    private final UUID player;
    private final List<Vector> points;
    private final BukkitTask timer;

    Outline(JavaPlugin plugin, UUID player, Placed build) {
        this.build = build;
        this.player = player;
        points = points(build);
        timer = Bukkit.getScheduler().runTaskTimer(plugin, this::show, 0, 10);
    }

    void end() {
        timer.cancel();
    }

    private void show() {
        // Looked up every time, so it comes back when the player rejoins.
        Player online = Bukkit.getPlayer(player);
        if (online == null || !online.getWorld().getUID().equals(build.world())) {
            return;
        }
        for (Vector at : points) {
            // Forced, because particles normally only show within 32 blocks.
            online.spawnParticle(Particle.DUST, at.getX(), at.getY(), at.getZ(), 1, 0, 0, 0, 0, DUST, true);
        }
    }

    private static List<Vector> points(Placed build) {
        Blueprint.Bounds box = build.design().blueprint().bounds();
        double[] low = {build.x() + box.minX(), build.y() + box.minY(), build.z() + box.minZ()};
        int[] size = {box.sizeX(), box.sizeY(), box.sizeZ()};
        List<Vector> points = new ArrayList<>();
        for (int along = 0; along < 3; along++) {
            int one = (along + 1) % 3, other = (along + 2) % 3;
            int steps = Math.min(size[along], MOST_PER_EDGE);
            for (int edge = 0; edge < 4; edge++) {
                for (int i = 0; i <= steps; i++) {
                    double[] at = low.clone();
                    at[along] += (double) size[along] * i / steps;
                    at[one] += (edge & 1) * size[one];
                    at[other] += (edge >> 1) * size[other];
                    points.add(new Vector(at[0], at[1], at[2]));
                }
            }
        }
        return points;
    }
}
