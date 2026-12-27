package dev.stevanoac.builder;

import com.sk89q.worldedit.EditSession;
import com.sk89q.worldedit.WorldEdit;
import com.sk89q.worldedit.WorldEditException;
import com.sk89q.worldedit.bukkit.BukkitAdapter;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldedit.world.block.BlockState;
import dev.stevanoac.commando.annotation.Command;
import dev.stevanoac.commando.annotation.Default;
import dev.stevanoac.commando.annotation.Help;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.structure.Mirror;
import org.bukkit.block.structure.StructureRotation;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.logging.Level;

/** /build &lt;description&gt; and /build undo. Everything here runs on the main thread; only the web request doesn't. */
@Command(name = "build", permission = "builder.build", description = "Design and place a build with AI")
final class BuildCommand {

    private static final int GAP = 3;
    // shortcut: undo is kept in memory, so it's lost on restart. Save it to disk if that starts to hurt.
    private static final int UNDO_LIMIT = 10;

    private final JavaPlugin plugin;
    private final Models models;
    private final Designer designer;
    private final ObjectFolder objects;
    private final Set<UUID> debugging;
    private final Set<UUID> waiting = new HashSet<>();
    private final Map<UUID, String> lastRequest = new HashMap<>();
    private final Map<UUID, Deque<EditSession>> history = new HashMap<>();

    BuildCommand(JavaPlugin plugin, Models models, Designer designer, ObjectFolder objects, Set<UUID> debugging) {
        this.plugin = plugin;
        this.models = models;
        this.designer = designer;
        this.objects = objects;
        this.debugging = debugging;
    }

    @Help(command = "build")
    public void help(CommandSender sender) {
        // Commando runs @Help handlers without checking the command's permission.
        if (!sender.hasPermission("builder.build")) {
            Chat.error(sender, "You don't have permission to do that.");
            return;
        }
        Chat.help(sender, models.current());
    }

    @Default
    public void build(Player player, String[] description) {
        if (description.length == 0) {
            help(player);
            return;
        }
        design(player, models.current(), String.join(" ", description));
    }

    @Command(name = "retry", description = "Try your last build again with another model")
    public void retry(Player player, ModelName model) {
        String request = lastRequest.get(player.getUniqueId());
        if (request == null) {
            Chat.info(player, "Nothing to retry yet.");
            return;
        }
        design(player, model.id(), request);
    }

    private void design(Player player, String model, String request) {
        UUID id = player.getUniqueId();
        if (waiting.contains(id)) {
            Chat.info(player, "Still working on your last build.");
            return;
        }

        if (Models.isChatGpt(model) && !player.hasPermission("builder.admin")) {
            Chat.error(player, "Only admins can build with ChatGPT, because it uses the owner's plan.");
            return;
        }

        plugin.reloadConfig();
        int maxSize = Math.clamp(plugin.getConfig().getInt("max-size", 64), 1, 256);
        long maxBlocks = Math.max(1, plugin.getConfig().getLong("max-blocks", 100_000));
        Location origin = player.getLocation();
        BlockFace facing = player.getFacing();
        waiting.add(id);
        lastRequest.put(id, request);
        Chat.info(player, "Designing with " + model + (Models.isChatGpt(model) ? ", using your ChatGPT plan" : "")
                + ". This can take a few minutes.");
        report(id, player.getName() + " asked " + model + " for: " + request);

        CompletableFuture
                .supplyAsync(() -> objects.load(maxSize, line -> report(id, line)), Thread::startVirtualThread)
                .thenCompose(saved -> designer.design(models.provider(model),
                                new DesignRequest(model, request, maxSize, maxBlocks, saved),
                                line -> report(id, line), line -> announce(id, line))
                        // Still on the background thread: working out the shapes of a big design would freeze the server.
                        .thenApply(answer -> {
                            try {
                                return Blueprint.parse(answer, maxSize, maxBlocks, saved, BuildCommand::isRealBlock);
                            } catch (BuildException e) {
                                throw new CompletionException(e);
                            }
                        }))
                .whenComplete((blueprint, error) ->
                        onMainThread(() -> finish(id, model, origin, facing, blueprint, error)));
    }

    private void finish(UUID id, String model, Location origin, BlockFace facing, Blueprint blueprint, Throwable error) {
        waiting.remove(id);
        Player player = Bukkit.getPlayer(id);
        if (error != null) {
            Throwable cause = error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
            if (cause instanceof BuildException) {
                fail(player, cause.getMessage());
                if (cause instanceof UnavailableException && player != null) {
                    if (Models.isChatGpt(model)) {
                        Chat.manageUsage(player);
                    }
                    Chat.offerModels(player, models.all().stream()
                            .filter(other -> !other.equalsIgnoreCase(model))
                            .filter(other -> !Models.isChatGpt(other) || player.hasPermission("builder.admin"))
                            .toList());
                }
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
            long started = System.nanoTime();
            place(id, blueprint, origin, facing);
            report(id, "Placed \"" + blueprint.name() + "\": " + blueprint.parts() + " parts, "
                    + blueprint.voxels().size() + " blocks in "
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

    /** Like {@link #report}, but the player always sees it. */
    private void announce(UUID id, String line) {
        plugin.getLogger().info(line);
        onMainThread(() -> {
            Player player = Bukkit.getPlayer(id);
            if (player != null) {
                Chat.info(player, line);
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
        for (Blueprint.Voxel voxel : blueprint.voxels()) {
            minX = Math.min(minX, voxel.x());
            minY = Math.min(minY, voxel.y());
            minZ = Math.min(minZ, voxel.z());
            maxX = Math.max(maxX, voxel.x());
            maxY = Math.max(maxY, voxel.y());
            maxZ = Math.max(maxZ, voxel.z());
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
        Map<BlockLook, BlockState> states = new HashMap<>();
        try (session) {
            for (Blueprint.Voxel voxel : blueprint.voxels()) {
                BlockState state = states.computeIfAbsent(
                        new BlockLook(voxel.block(), voxel.flipX(), voxel.flipZ(), voxel.turns()), BlockLook::state);
                session.setBlock(offset.add(voxel.x(), voxel.y(), voxel.z()), state);
            }
        }
    }

    private record BlockLook(String block, boolean flipX, boolean flipZ, int turns) {

        BlockState state() {
            BlockData data = Bukkit.createBlockData(block);
            data.rotate(StructureRotation.values()[turns]);
            if (flipX) {
                data.mirror(Mirror.FRONT_BACK);
            }
            if (flipZ) {
                data.mirror(Mirror.LEFT_RIGHT);
            }
            return BukkitAdapter.adapt(data);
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
