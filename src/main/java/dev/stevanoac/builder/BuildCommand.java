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
import dev.stevanoac.commando.annotation.Help;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.block.BlockFace;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import java.util.logging.Level;

/** /build &lt;description&gt; and /build undo. Everything here runs on the main thread; only the web request doesn't. */
@Command(name = "build", permission = "builder.build", description = "Design and place a build with AI")
final class BuildCommand {

    private static final int GAP = 3;
    // shortcut: undo is kept in memory, so it's lost on restart. Save it to disk if that starts to hurt.
    private static final int UNDO_LIMIT = 10;

    private final JavaPlugin plugin;
    private final Gemini gemini;
    private final Set<UUID> debugging;
    private final Set<UUID> waiting = new HashSet<>();
    private final Map<UUID, Deque<EditSession>> history = new HashMap<>();

    BuildCommand(JavaPlugin plugin, Gemini gemini, Set<UUID> debugging) {
        this.plugin = plugin;
        this.gemini = gemini;
        this.debugging = debugging;
    }

    @Help(command = "build")
    public void help(CommandSender sender) {
        // Commando runs @Help handlers without checking the command's permission.
        if (!sender.hasPermission("builder.build")) {
            Chat.error(sender, "You don't have permission to do that.");
            return;
        }
        plugin.reloadConfig();
        Chat.help(sender, plugin.getConfig().getString("model", "gemini-3.8-flash"));
    }

    @Default
    public void build(Player player, String[] description) {
        if (description.length == 0) {
            help(player);
            return;
        }
        UUID id = player.getUniqueId();
        if (waiting.contains(id)) {
            Chat.info(player, "Still working on your last build.");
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
            Chat.error(player, "Add your Gemini API key to plugins/Builder/keys.yml first.");
            return;
        }

        String request = String.join(" ", description);
        Location origin = player.getLocation();
        BlockFace facing = player.getFacing();
        waiting.add(id);
        Chat.info(player, "Designing with " + model + ". This can take a few minutes.");
        report(id, player.getName() + " asked " + model + " for: " + request);

        gemini.design(key, model, request, maxSize, maxBlocks, line -> report(id, line)).whenComplete((answer, error) ->
                onMainThread(() -> finish(id, origin, facing, maxSize, maxBlocks, answer, error)));
    }

    private void finish(UUID id, Location origin, BlockFace facing, int maxSize, long maxBlocks,
                        String answer, Throwable error) {
        waiting.remove(id);
        Player player = Bukkit.getPlayer(id);
        if (error != null) {
            Throwable cause = error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
            if (cause instanceof BuildException) {
                fail(player, cause.getMessage());
            } else {
                plugin.getLogger().log(Level.SEVERE, "Unexpected error while designing", cause);
                fail(player, "Something broke in the plugin: " + cause + ". Details are in the console.");
            }
            return;
        }
        if (player == null) {
            plugin.getLogger().info("Design finished, but the player left, so nothing was placed.");
            return;
        }
        try {
            Blueprint blueprint = Blueprint.parse(answer, maxSize, maxBlocks, BuildCommand::isRealBlock);
            long started = System.nanoTime();
            place(id, blueprint, origin, facing);
            report(id, "Placed \"" + blueprint.name() + "\": " + blueprint.boxes().size() + " boxes in "
                    + (System.nanoTime() - started) / 1_000_000 + " ms");
            Chat.built(player, blueprint.name());
        } catch (BuildException e) {
            fail(player, e.getMessage());
        } catch (WorldEditException | RuntimeException e) {
            plugin.getLogger().log(Level.SEVERE, "Placing the build failed", e);
            fail(player, "Something broke while placing the build: " + e + ". Use /build undo to clean up.");
        }
    }

    private void fail(Player player, String reason) {
        plugin.getLogger().warning("Build failed: " + reason);
        if (player != null) {
            Chat.error(player, reason);
        }
    }

    /** Logs progress to the console, and to the player's chat if they turned debug on. Safe from any thread. */
    private void report(UUID id, String line) {
        plugin.getLogger().info(line);
        onMainThread(() -> {
            Player player = Bukkit.getPlayer(id);
            if (player != null && debugging.contains(id)) {
                Chat.debug(player, line);
            }
        });
    }

    private void onMainThread(Runnable task) {
        if (plugin.isEnabled()) {
            Bukkit.getScheduler().runTask(plugin, task);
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
            Chat.info(player, "Nothing to undo.");
            return;
        }
        EditSession build = builds.peek();
        try (EditSession session = WorldEdit.getInstance().newEditSession(build.getWorld())) {
            build.undo(session);
        }
        builds.pop();
        report(player.getUniqueId(), player.getName() + " undid their last build");
        Chat.success(player, "Build removed.");
    }

    private static boolean isRealBlock(String block) {
        try {
            Bukkit.createBlockData(block);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }
}
