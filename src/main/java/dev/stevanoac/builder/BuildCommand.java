package dev.stevanoac.builder;

import com.sk89q.worldedit.EditSession;
import com.sk89q.worldedit.WorldEdit;
import com.sk89q.worldedit.WorldEditException;
import com.sk89q.worldedit.bukkit.BukkitAdapter;
import com.sk89q.worldedit.function.pattern.Pattern;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldedit.regions.CuboidRegion;
import dev.stevanoac.commando.annotation.Command;
import dev.stevanoac.commando.annotation.Default;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.block.BlockFace;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.net.http.HttpResponse;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;

/** /build &lt;description&gt; and /build undo. Everything here runs on the main thread; only the web request doesn't. */
@Command(name = "build", permission = "builder.build", description = "Design and place a build with AI")
final class BuildCommand {

    private static final int GAP = 3;
    // shortcut: undo is kept in memory, so it's lost on restart. Save it to disk if that starts to hurt.
    private static final int UNDO_LIMIT = 10;

    private final JavaPlugin plugin;
    private final Gemini gemini;
    private final Set<UUID> waiting = new HashSet<>();
    private final Map<UUID, Deque<EditSession>> history = new HashMap<>();

    BuildCommand(JavaPlugin plugin, Gemini gemini) {
        this.plugin = plugin;
        this.gemini = gemini;
    }

    @Default
    public void build(Player player, String[] description) {
        if (description.length == 0) {
            tell(player, "Usage: /build <description> or /build undo", NamedTextColor.YELLOW);
            return;
        }
        UUID id = player.getUniqueId();
        if (waiting.contains(id)) {
            tell(player, "Still working on your last build.", NamedTextColor.YELLOW);
            return;
        }

        // Both files are read every time, so edits work without a restart.
        plugin.reloadConfig();
        String model = plugin.getConfig().getString("model", "gemini-3.8-flash");
        int maxSize = Math.clamp(plugin.getConfig().getInt("max-size", 64), 1, 256);
        long maxBlocks = Math.max(1, plugin.getConfig().getLong("max-blocks", 100_000));
        String key = YamlConfiguration.loadConfiguration(new File(plugin.getDataFolder(), "keys.yml"))
                .getString("google", "").trim();
        if (key.isEmpty()) {
            tell(player, "Add your Gemini API key to plugins/Builder/keys.yml first.", NamedTextColor.RED);
            return;
        }

        Location origin = player.getLocation();
        BlockFace facing = player.getFacing();
        waiting.add(id);
        tell(player, "Designing with " + model + ". This can take a minute or two...", NamedTextColor.GRAY);

        gemini.design(key, model, String.join(" ", description), maxSize, maxBlocks).whenComplete((response, error) -> {
            if (plugin.isEnabled()) {
                Bukkit.getScheduler().runTask(plugin,
                        () -> finish(id, origin, facing, maxSize, maxBlocks, response, error));
            }
        });
    }

    private void finish(UUID id, Location origin, BlockFace facing, int maxSize, long maxBlocks,
                        HttpResponse<String> response, Throwable error) {
        waiting.remove(id);
        Player player = Bukkit.getPlayer(id);
        if (player == null) {
            return;
        }
        if (error != null) {
            plugin.getLogger().log(Level.WARNING, "Request to Gemini failed", error);
            tell(player, "Couldn't get an answer from Gemini. Check your internet connection and try again.", NamedTextColor.RED);
            return;
        }
        try {
            String answer = Gemini.readAnswer(response.statusCode(), response.body());
            Blueprint blueprint = Blueprint.parse(answer, maxSize, maxBlocks, BuildCommand::isRealBlock);
            place(id, blueprint, origin, facing);
            tell(player, "Built \"" + blueprint.name() + "\". Use /build undo to remove it.", NamedTextColor.GREEN);
        } catch (BuildException e) {
            plugin.getLogger().warning("Build rejected: " + e.getMessage());
            tell(player, e.getMessage(), NamedTextColor.RED);
        } catch (WorldEditException | RuntimeException e) {
            plugin.getLogger().log(Level.SEVERE, "Placing the build failed", e);
            tell(player, "Something broke while placing the build. Use /build undo to clean up; details are in the console.",
                    NamedTextColor.RED);
        }
    }

    /** Places the build in front of where the player stood, centred on them, with its lowest layer at their feet. */
    private void place(UUID id, Blueprint blueprint, Location origin, BlockFace facing) throws BuildException, WorldEditException {
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = 0, maxY = 0, maxZ = 0;
        for (Blueprint.Box box : blueprint.boxes()) {
            minX = Math.min(minX, box.x1());
            minY = Math.min(minY, box.y1());
            minZ = Math.min(minZ, box.z1());
            maxX = Math.max(maxX, box.x2());
            maxY = Math.max(maxY, box.y2());
            maxZ = Math.max(maxZ, box.z2());
        }
        int sizeX = maxX - minX + 1, sizeY = maxY - minY + 1, sizeZ = maxZ - minZ + 1;

        int startX = switch (facing) {
            case EAST -> origin.getBlockX() + GAP;
            case WEST -> origin.getBlockX() - GAP - sizeX + 1;
            default -> origin.getBlockX() - sizeX / 2;
        };
        int startZ = switch (facing) {
            case SOUTH -> origin.getBlockZ() + GAP;
            case NORTH -> origin.getBlockZ() - GAP - sizeZ + 1;
            default -> origin.getBlockZ() - sizeZ / 2;
        };
        int startY = origin.getBlockY();
        if (startY < origin.getWorld().getMinHeight() || startY + sizeY > origin.getWorld().getMaxHeight()) {
            throw new BuildException("There isn't enough height here: the build is " + sizeY + " blocks tall.");
        }

        BlockVector3 offset = BlockVector3.at(startX - minX, startY - minY, startZ - minZ);
        EditSession session = WorldEdit.getInstance().newEditSession(BukkitAdapter.adapt(origin.getWorld()));
        Deque<EditSession> builds = history.computeIfAbsent(id, key -> new ArrayDeque<>());
        // Recorded before placing, so a build that fails halfway can still be undone.
        builds.push(session);
        if (builds.size() > UNDO_LIMIT) {
            builds.removeLast();
        }
        try (session) {
            for (Blueprint.Box box : blueprint.boxes()) {
                CuboidRegion region = new CuboidRegion(
                        offset.add(box.x1(), box.y1(), box.z1()), offset.add(box.x2(), box.y2(), box.z2()));
                Pattern block = BukkitAdapter.adapt(Bukkit.createBlockData(box.block()));
                if (box.hollow()) {
                    session.makeCuboidFaces(region, block);
                } else {
                    session.setBlocks(region, block);
                }
            }
        }
    }

    @Command(name = "undo", description = "Remove your last build")
    public void undo(Player player) {
        Deque<EditSession> builds = history.get(player.getUniqueId());
        if (builds == null || builds.isEmpty()) {
            tell(player, "Nothing to undo.", NamedTextColor.YELLOW);
            return;
        }
        EditSession build = builds.peek();
        try (EditSession session = WorldEdit.getInstance().newEditSession(build.getWorld())) {
            build.undo(session);
        }
        builds.pop();
        tell(player, "Build removed.", NamedTextColor.GREEN);
    }

    private static boolean isRealBlock(String block) {
        try {
            Bukkit.createBlockData(block);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static void tell(Player player, String message, NamedTextColor color) {
        player.sendMessage(Component.text(message, color));
    }
}
