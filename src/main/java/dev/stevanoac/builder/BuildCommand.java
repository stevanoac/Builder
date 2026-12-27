package dev.stevanoac.builder;

import com.sk89q.worldedit.EditSession;
import com.sk89q.worldedit.WorldEdit;
import com.sk89q.worldedit.WorldEditException;
import com.sk89q.worldedit.bukkit.BukkitAdapter;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldedit.world.World;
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
import java.util.IntSummaryStatistics;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.BiConsumer;
import java.util.logging.Level;
import java.util.stream.Collectors;

/** /build &lt;description&gt;, --ref, improve, undo and retry. Everything here runs on the main thread; only the web request doesn't. */
@Command(name = "build", permission = "builder.build", description = "Design and place a build with AI")
final class BuildCommand {

    private static final int GAP = 3;
    // shortcut: undo is kept in memory, so it's lost on restart. Save it to disk if that starts to hurt.
    private static final int UNDO_LIMIT = 10;

    private final JavaPlugin plugin;
    private final Models models;
    private final Designer designer;
    private final ObjectFolder objects;
    private final ReferenceFolder references;
    private final Set<UUID> debugging;
    private final Set<UUID> waiting = new HashSet<>();
    private final Map<UUID, BiConsumer<Player, String>> lastRequest = new HashMap<>();
    private final Map<UUID, Deque<Placed>> history = new HashMap<>();

    /** What the player asked for. {@code reference} is a folder name, or null. */
    private record Idea(String description, String reference) {}

    private record Design(String json, Blueprint blueprint) {}

    /** A build in the world. {@code improves} means it took the place of the one before it in the history. */
    private record Placed(EditSession session, boolean improves, Idea idea, Design design, BlockVector3 offset) {}

    BuildCommand(JavaPlugin plugin, Models models, Designer designer, ObjectFolder objects, ReferenceFolder references,
                 Set<UUID> debugging) {
        this.plugin = plugin;
        this.models = models;
        this.designer = designer;
        this.objects = objects;
        this.references = references;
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
        if (List.of(description).contains("--ref")) {
            Chat.info(player, "Put --ref first: /build --ref <folder> <description>");
            return;
        }
        design(player, models.current(), new Idea(String.join(" ", description), null), null, "");
    }

    @Command(name = "--ref", description = "Build in the style of your references")
    public void buildLike(Player player, ReferenceName reference, String[] description) {
        if (description.length == 0) {
            Chat.info(player, "Say what to build too: /build --ref " + reference.folder() + " <description>");
            return;
        }
        design(player, models.current(), new Idea(String.join(" ", description), reference.folder()), null, "");
    }

    @Command(name = "improve", description = "Fix or change your last build")
    public void improve(Player player, String[] changes) {
        Placed build = last(player.getUniqueId());
        if (build == null) {
            Chat.info(player, "Nothing to improve yet. Builds from before a restart can't be improved.");
            return;
        }
        design(player, models.current(), build.idea, build, String.join(" ", changes));
    }

    private Placed last(UUID id) {
        Deque<Placed> builds = history.get(id);
        return builds == null ? null : builds.peek();
    }

    @Command(name = "retry", description = "Try your last build again with another model")
    public void retry(Player player, ModelName model) {
        BiConsumer<Player, String> request = lastRequest.get(player.getUniqueId());
        if (request == null) {
            Chat.info(player, "Nothing to retry yet.");
            return;
        }
        request.accept(player, model.id());
    }

    /** Designs something new, or a better version of {@code target} if that isn't null. */
    private void design(Player player, String model, Idea idea, Placed target, String feedback) {
        UUID id = player.getUniqueId();
        if (waiting.contains(id)) {
            Chat.info(player, "Still working on your last build.");
            return;
        }
        if (target != null && last(id) != target) {
            Chat.info(player, "That isn't your last build anymore, so it can't be improved.");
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
        lastRequest.put(id, (who, other) -> design(who, other, idea, target, feedback));
        Chat.info(player, (target == null ? "Designing with " : "Improving \"" + target.design.blueprint.name() + "\" with ")
                + model + (Models.isChatGpt(model) ? ", using your ChatGPT plan" : "")
                + (idea.reference == null ? "" : ", in the style of \"" + idea.reference + "\"") + ". This can take a few minutes.");
        report(id, player.getName() + " asked " + model + (target == null ? " for: " + idea.description
                : " to improve \"" + target.design.blueprint.name() + "\": " + (feedback.isEmpty() ? "find mistakes" : feedback))
                + (idea.reference == null ? "" : ", with references from " + idea.reference));

        CompletableFuture
                .supplyAsync(() -> objects.load(maxSize, line -> report(id, line)), Thread::startVirtualThread)
                .thenCompose(saved -> designer.design(models.provider(model),
                                new DesignRequest(model, idea.description, maxSize, maxBlocks, saved,
                                        revision(target, feedback), references(id, idea.reference)),
                                line -> report(id, line), line -> announce(id, line))
                        // Still on the background thread: working out the shapes of a big design would freeze the server.
                        .thenApply(answer -> {
                            try {
                                return new Design(answer, Blueprint.parse(answer, maxSize, maxBlocks, saved, BuildCommand::isRealBlock));
                            } catch (BuildException e) {
                                throw new CompletionException(e);
                            }
                        }))
                .whenComplete((design, error) -> onMainThread(() ->
                        finish(id, model, idea, target, feedback, origin, facing, design, error)));
    }

    private List<DesignRequest.Reference> references(UUID id, String folder) {
        if (folder == null) {
            return List.of();
        }
        try {
            List<DesignRequest.Reference> loaded = references.load(folder, BuildCommand::colour, line -> announce(id, line));
            report(id, "Using " + loaded.size() + " references: "
                    + loaded.stream().map(DesignRequest.Reference::about).collect(Collectors.joining("; ")));
            return loaded;
        } catch (BuildException e) {
            throw new CompletionException(e);
        }
    }

    private static DesignRequest.Revision revision(Placed target, String feedback) {
        return target == null ? null : new DesignRequest.Revision(target.design.json, feedback,
                Picture.views(target.design.blueprint.voxels(), BuildCommand::colour));
    }

    private void finish(UUID id, String model, Idea idea, Placed target, String feedback, Location origin,
                        BlockFace facing, Design design, Throwable error) {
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
        if (target != null && last(id) != target) {
            fail(player, "You removed that build while it was being improved, so nothing was placed.");
            return;
        }
        Blueprint blueprint = design.blueprint;
        try {
            long started = System.nanoTime();
            if (target == null) {
                World world = BukkitAdapter.adapt(origin.getWorld());
                place(id, world, false, idea, design, inFrontOf(origin, facing, blueprint));
            } else {
                // Later improvements must know about this change, or they might take it back.
                Idea wanted = feedback.isEmpty() ? idea
                        : new Idea(idea.description + "\nLater change: " + feedback, idea.reference);
                place(id, target.session.getWorld(), true, wanted, design, target.offset);
            }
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

    /** What to add to a design's coordinates so it's in front of the player, centred on them, with its lowest layer at their feet. */
    private static BlockVector3 inFrontOf(Location origin, BlockFace facing, Blueprint blueprint) {
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = 0, maxZ = 0;
        for (Blueprint.Voxel voxel : blueprint.voxels()) {
            minX = Math.min(minX, voxel.x());
            minY = Math.min(minY, voxel.y());
            minZ = Math.min(minZ, voxel.z());
            maxX = Math.max(maxX, voxel.x());
            maxZ = Math.max(maxZ, voxel.z());
        }
        int sizeX = maxX - minX + 1, sizeZ = maxZ - minZ + 1;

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
        return BlockVector3.at(startX - minX, origin.getBlockY() - minY, startZ - minZ);
    }

    private void place(UUID id, World world, boolean improves, Idea idea, Design design, BlockVector3 offset)
            throws BuildException, WorldEditException {
        Blueprint blueprint = design.blueprint;
        IntSummaryStatistics heights = blueprint.voxels().stream().mapToInt(Blueprint.Voxel::y).summaryStatistics();
        if (heights.getMin() + offset.y() < world.getMinY() || heights.getMax() + offset.y() > world.getMaxY()) {
            throw new BuildException("There isn't enough height here: the build is "
                    + (heights.getMax() - heights.getMin() + 1) + " blocks tall.");
        }

        Deque<Placed> builds = history.computeIfAbsent(id, key -> new ArrayDeque<>());
        if (improves) {
            try (EditSession restore = WorldEdit.getInstance().newEditSession(world)) {
                builds.element().session.undo(restore);
            }
        }
        EditSession session = WorldEdit.getInstance().newEditSession(world);
        // Recorded before placing, so a build that fails halfway can still be undone.
        builds.push(new Placed(session, improves, idea, design, offset));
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
        Placed build = last(player.getUniqueId());
        if (build == null) {
            Chat.info(player, "Nothing to undo.");
            return;
        }
        boolean restored = undoLast(history.get(player.getUniqueId()));
        report(player.getUniqueId(), player.getName() + " undid " + (restored ? "their last improvement" : "their last build"));
        Chat.success(player, restored ? "Improvement removed. The version before it is back." : "Build removed.");
    }

    /** Returns whether an earlier version of the same build was put back. */
    private static boolean undoLast(Deque<Placed> builds) {
        Placed build = builds.element();
        try (EditSession session = WorldEdit.getInstance().newEditSession(build.session.getWorld())) {
            build.session.undo(session);
        }
        builds.pop();
        if (!build.improves || builds.isEmpty()) {
            return false;
        }
        Placed before = builds.element();
        try (EditSession session = WorldEdit.getInstance().newEditSession(before.session.getWorld())) {
            before.session.redo(session);
        }
        return true;
    }

    /** The colour a map shows for this block, which is close to its average colour. */
    private static int colour(String block) {
        int colour = Bukkit.createBlockData(block).getMapColor().asRGB();
        // Maps leave out glass, torches and the like, which would come out black.
        return colour == 0 ? 0xCFE3EA : colour;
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
