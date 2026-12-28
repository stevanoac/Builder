package dev.stevanoac.builder.command;

import com.sk89q.worldedit.EditSession;
import com.sk89q.worldedit.WorldEdit;
import com.sk89q.worldedit.WorldEditException;
import com.sk89q.worldedit.bukkit.BukkitAdapter;
import com.sk89q.worldedit.extent.clipboard.BlockArrayClipboard;
import com.sk89q.worldedit.extent.clipboard.Clipboard;
import com.sk89q.worldedit.function.operation.ForwardExtentCopy;
import com.sk89q.worldedit.function.operation.Operations;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldedit.regions.CuboidRegion;
import com.sk89q.worldedit.util.concurrency.LazyReference;
import com.sk89q.worldedit.world.World;
import com.sk89q.worldedit.world.block.BaseBlock;
import com.sk89q.worldedit.world.block.BlockState;
import com.sk89q.worldedit.world.block.BlockStateHolder;
import dev.stevanoac.builder.ai.Designer;
import dev.stevanoac.builder.ai.Models;
import dev.stevanoac.builder.ai.Progress;
import dev.stevanoac.builder.ai.provider.Provider;
import dev.stevanoac.builder.ai.request.DesignRequest;
import dev.stevanoac.builder.chat.Chat;
import dev.stevanoac.builder.design.BlockNames;
import dev.stevanoac.builder.design.Blueprint;
import dev.stevanoac.builder.design.Picture;
import dev.stevanoac.builder.design.Sizes;
import dev.stevanoac.builder.error.BuildException;
import dev.stevanoac.builder.error.TooBigException;
import dev.stevanoac.builder.error.UnavailableException;
import dev.stevanoac.builder.storage.History;
import dev.stevanoac.builder.storage.ObjectFolder;
import dev.stevanoac.builder.storage.Placed;
import dev.stevanoac.builder.storage.Placed.Design;
import dev.stevanoac.builder.storage.Placed.Idea;
import dev.stevanoac.builder.storage.ReferenceFolder;
import dev.stevanoac.builder.storage.Usage;
import dev.stevanoac.commando.annotation.Command;
import dev.stevanoac.commando.annotation.Default;
import dev.stevanoac.commando.annotation.Help;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.structure.Mirror;
import org.bukkit.block.structure.StructureRotation;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.plugin.java.JavaPlugin;
import org.enginehub.linbus.stream.LinBinaryIO;
import org.enginehub.linbus.tree.LinCompoundTag;
import org.enginehub.linbus.tree.LinRootEntry;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Arrays;
import java.util.Base64;
import java.util.BitSet;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.IntSummaryStatistics;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.BiConsumer;
import java.util.function.IntPredicate;
import java.util.logging.Level;
import java.util.stream.Collectors;

/** /build &lt;description&gt;, --ref, --blocks, improve, cancel, undo, save and retry. Everything here runs on the main thread; only the web request doesn't. */
@Command(name = "build", permission = "builder.build", description = "Design and place a build with AI")
public final class BuildCommand {

    private static final int GAP = 3;
    /** The highest max-size allowed. */
    static final int LARGEST = 256;

    /** A request that was stopped because it needs {@code size} blocks along a side. */
    private record Oversized(String model, Idea idea, Placed target, String feedback, int size) {}

    private final JavaPlugin plugin;
    private final Models models;
    private final Designer designer;
    private final ObjectFolder objects;
    private final ReferenceFolder references;
    private final Set<UUID> debugging;
    private final Usage usage;
    private final Map<UUID, Job> jobs = new HashMap<>();
    private final Map<UUID, Oversized> oversized = new HashMap<>();
    private final Map<UUID, BiConsumer<Player, String>> lastRequest = new HashMap<>();
    private final History history;
    private final BlockNames names;
    private final BlockMenu menu;

    public BuildCommand(JavaPlugin plugin, Models models, Designer designer, ObjectFolder objects, ReferenceFolder references,
                 History history, Usage usage, Set<UUID> debugging) {
        this.plugin = plugin;
        this.models = models;
        this.designer = designer;
        this.objects = objects;
        this.references = references;
        this.history = history;
        this.usage = usage;
        this.debugging = debugging;
        // Full blocks that stay where they are first, so they win when several fit equally well.
        names = new BlockNames(Arrays.stream(Material.values())
                .filter(type -> !type.isLegacy() && type.isBlock() && !type.isAir())
                .filter(type -> type.isItem() || type.name().contains("_WALL_"))
                .sorted(Comparator.comparing((Material type) -> !type.isOccluding() || type.hasGravity())
                        .thenComparing(type -> type.name().length()).thenComparing(Material::name))
                .map(type -> type.getKey().getKey()).toList(), BuildCommand::isRealBlock);
        menu = new BlockMenu(plugin, names, history::last, this::swap);
        Bukkit.getPluginManager().registerEvents(new ChestWindow.Clicks(plugin), plugin);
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
        design(player, models.current(), new Idea(String.join(" ", description), null), null, "", false);
    }

    @Command(name = "--ref", description = "Build in the style of your references")
    public void buildLike(Player player, ReferenceName reference, String[] description) {
        if (description.length == 0) {
            Chat.info(player, "Say what to build too: /build --ref " + reference.folder() + " <description>");
            return;
        }
        design(player, models.current(), new Idea(String.join(" ", description), reference.folder()), null, "", false);
    }

    @Command(name = "improve", description = "Fix or change your last build")
    public void improve(Player player, String[] changes) {
        Placed build = history.last(player.getUniqueId());
        if (build == null) {
            Chat.info(player, "Nothing to improve yet.");
            return;
        }
        design(player, models.current(), build.idea(), build, String.join(" ", changes), false);
    }

    @Command(name = "cancel", description = "Stop the design being made")
    public void cancel(Player player) {
        Job job = jobs.remove(player.getUniqueId());
        if (job == null) {
            Chat.info(player, "Nothing to cancel.");
            return;
        }
        job.cancel();
        report(player.getUniqueId(), player.getName() + " cancelled their design");
        Chat.success(player, "Cancelled. Nothing was placed.");
    }

    @Command(name = "--fit", description = "Scale the build down to the size limit")
    public void fit(Player player) {
        Oversized build = oversized.get(player.getUniqueId());
        if (build == null) {
            Chat.info(player, "There's no build waiting for a size.");
            return;
        }
        String note = "Scale it down so that no side is longer than " + maxSize() + " blocks, whatever size is asked for above.";
        Idea idea = build.target() != null ? build.idea()
                : new Idea(build.idea().description() + "\n" + note, build.idea().reference());
        design(player, build.model(), idea, build.target(),
                build.target() == null ? "" : (build.feedback() + "\n" + note).strip(), true);
    }

    @Command(name = "--raise", permission = "builder.admin", description = "Raise the size limit for the build")
    public void raise(Player player) {
        Oversized build = oversized.get(player.getUniqueId());
        if (build == null || build.size() > LARGEST) {
            Chat.info(player, "There's no build waiting for a higher limit.");
            return;
        }
        if (build.size() > maxSize()) {
            try {
                models.editable().set("max-size", build.size());
            } catch (BuildException e) {
                Chat.error(player, e.getMessage());
                return;
            }
            plugin.saveConfig();
            plugin.getLogger().info(player.getName() + " raised max-size to " + build.size());
            Chat.success(player, "The limit is now " + build.size() + " blocks for every build.");
        }
        design(player, build.model(), build.idea(), build.target(), build.feedback(), true);
    }

    @Command(name = "--blocks", description = "Change blocks the AI got wrong")
    public void blocks(Player player) {
        menu.open(player);
    }

    /** Uses {@code block} where the AI wanted {@code wanted}, except where the player or someone else changed the build since. */
    private void swap(Player player, String wanted, String block) {
        UUID id = player.getUniqueId();
        if (jobs.containsKey(id)) {
            Chat.info(player, "Wait until the design is finished, or stop it with /build cancel.");
            return;
        }
        Placed old = history.last(id);
        Blueprint blueprint = old.design().blueprint().replace(wanted, block, names);
        Placed build = new Placed(old.world(), old.improves(), old.idea(), new Design(old.design().json(), blueprint),
                old.x(), old.y(), old.z(), old.before());
        try {
            World world = world(build.world());
            List<BlockState> was = states(old), now = states(build);
            BitSet covered = history.covered(id);
            Set<BlockVector3> kept = holdingItems(old, covered).keySet();
            BitSet changing = new BitSet();
            Set<BlockVector3> left = new LinkedHashSet<>();
            for (int i = 0; i < now.size(); i++) {
                String instead = blueprint.voxels().get(i).instead();
                if (instead == null || !BlockNames.id(instead).equals(wanted) || covered.get(i)) {
                    continue;
                }
                BlockVector3 at = at(build, i);
                if (kept.contains(at)) {
                    left.add(at);
                } else if (world.getBlock(at).getBlockType().equals(was.get(i).getBlockType())) {
                    changing.set(i);
                }
            }
            // Recorded first, so undo knows about it even if placing fails halfway.
            history.replaceLast(id, build, (i, seen) -> now.get(i).equals(was.get(i)) || seen.contains("|")
                    || !BlockNames.id(seen).equals(BlockNames.id(was.get(i).getAsString())) ? seen : now.get(i).getAsString());
            set(build, now, changing::get);
            report(id, player.getName() + " changed " + changing.cardinality() + " blocks from " + wanted + " to " + block);
            Chat.success(player, "Changed " + (changing.cardinality() == 1 ? "1 block" : changing.cardinality() + " blocks") + " to " + block + ".");
            tellLeft(player, left);
        } catch (BuildException e) {
            Chat.error(player, e.getMessage());
        } catch (WorldEditException | RuntimeException e) {
            plugin.getLogger().log(Level.SEVERE, "Changing blocks failed", e);
            Chat.error(player, "Something broke while changing the blocks: " + e + ". Details are in the console.");
        }
    }

    /** Removes every progress line and window, for when the plugin stops. */
    public void close() {
        ChestWindow.closeAll();
        jobs.values().forEach(Job::end);
    }

    /** From config.yml, which is read again so edits work without a restart. */
    private int maxSize() {
        plugin.reloadConfig();
        return Math.clamp(plugin.getConfig().getInt("max-size", 64), 1, LARGEST);
    }

    private void offerSize(Player player, Oversized build, int limit) {
        oversized.put(player.getUniqueId(), build);
        Chat.offerSize(player, limit, build.size() > limit && build.size() <= LARGEST
                && player.hasPermission("builder.admin") ? build.size() : 0);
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

    /**
     * Designs something new, or a better version of {@code improved} if that isn't null. {@code sizeAgreed} means the player
     * already chose what to do about a size over the limit.
     */
    private void design(Player player, String model, Idea idea, Placed improved, String feedback, boolean sizeAgreed) {
        UUID id = player.getUniqueId();
        if (jobs.containsKey(id)) {
            Chat.info(player, "Still working on your last build. Stop it with /build cancel.");
            return;
        }
        if (improved != null && !isLast(id, improved)) {
            Chat.info(player, "That isn't your last build anymore, so it can't be improved.");
            return;
        }
        // Its blocks may have been changed since.
        Placed target = improved == null ? null : history.last(id);

        if (Models.isChatGpt(model) && !player.hasPermission("builder.admin")) {
            Chat.error(player, "Only admins can build with ChatGPT, because it uses the owner's plan.");
            return;
        }

        // Everything that can go wrong without asking the AI is checked before sending anything.
        Provider provider = models.provider(model);
        try {
            provider.ready();
        } catch (BuildException e) {
            Chat.error(player, e.getMessage());
            return;
        }
        int maxSize = maxSize();
        int asked = Sizes.asked(target == null ? idea.description() : feedback);
        if (!sizeAgreed && asked > maxSize) {
            Chat.error(player, "You asked for " + asked + " blocks, but the limit is " + maxSize + ". Nothing was sent to the AI."
                    + (asked > LARGEST ? " The limit can't go above " + LARGEST + "." : ""));
            offerSize(player, new Oversized(model, idea, target, feedback, asked), maxSize);
            return;
        }
        oversized.remove(id);
        long maxBlocks = Math.max(1, plugin.getConfig().getLong("max-blocks", 100_000));
        Location origin = player.getLocation();
        BlockFace facing = player.getFacing();
        Job job = new Job(plugin, id, model);
        jobs.put(id, job);
        lastRequest.put(id, (who, other) -> design(who, other, idea, target, feedback, true));
        Chat.designing(player, target == null ? "Designing with " : "Improving \"" + target.design().blueprint().name() + "\" with ", model,
                (Models.isChatGpt(model) ? ", using your ChatGPT plan" : "")
                + (idea.reference() == null ? "" : ", in the style of \"" + idea.reference() + "\"") + ". This can take a few minutes.");
        report(id, player.getName() + " asked " + model + (target == null ? " for: " + idea.description()
                : " to improve \"" + target.design().blueprint().name() + "\": " + (feedback.isEmpty() ? "find mistakes" : feedback))
                + (idea.reference() == null ? "" : ", with references from " + idea.reference()));

        CompletableFuture
                .supplyAsync(() -> objects.load(maxSize, line -> report(id, line)), Thread::startVirtualThread)
                .thenCompose(saved -> job.send(() -> designer.design(provider,
                                new DesignRequest(model, idea.description(), maxSize, maxBlocks, saved,
                                        revision(target, feedback), references(id, idea.reference())),
                                progress(id, model, job, saved.keySet()), line -> announce(id, line)))
                        // Still on the background thread: working out the shapes of a big design would freeze the server.
                        .thenApply(answer -> {
                            job.step(Progress.Step.CHECKING, "");
                            try {
                                return new Design(answer, Blueprint.parse(answer, maxSize, maxBlocks, saved, names));
                            } catch (BuildException e) {
                                throw new CompletionException(e);
                            }
                        }))
                .whenComplete((design, error) -> onMainThread(() ->
                        finish(id, job, model, idea, target, feedback, origin, facing, design, error)));
    }

    private Progress progress(UUID id, String model, Job job, Set<String> objects) {
        job.step(Progress.Step.WAITING, "");
        return new Progress() {
            private BlockNames.Reader written = new BlockNames.Reader();

            @Override
            public void wrote(String piece) {
                List<String> found = written.add(piece);
                if (written.parts() > 0) {
                    job.step(Step.WRITING, written.parts() == 1 ? "1 part" : written.parts() + " parts");
                }
                found.stream().filter(name -> !objects.contains(name)).map(names::explain)
                        .filter(Objects::nonNull).forEach(line -> report(id, line));
            }

            @Override
            public void accept(String line) {
                report(id, line);
            }

            @Override
            public void step(Step step, String detail) {
                if (step == Step.RETRYING) {
                    // The next attempt starts from nothing.
                    written = new BlockNames.Reader();
                }
                job.step(step, detail);
            }

            @Override
            public void used(long tokens) {
                report(id, usage.add(model, tokens));
                onMainThread(() -> {
                    Player player = Bukkit.getPlayer(id);
                    if (player != null && debugging.contains(id)) {
                        Chat.usagePage(player, Models.isChatGpt(model));
                    }
                });
            }
        };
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

    private DesignRequest.Revision revision(Placed target, String feedback) {
        return target == null ? null : new DesignRequest.Revision(
                names.corrected(target.design().blueprint(), target.design().json()), feedback,
                Picture.views(target.design().blueprint().voxels(), BuildCommand::colour));
    }

    /** Compares the AI's answers, because the rest can change: its blocks, and what was there before it. */
    private boolean isLast(UUID id, Placed build) {
        Placed last = history.last(id);
        return last != null && last.design().json().equals(build.design().json());
    }

    private void finish(UUID id, Job job, String model, Idea idea, Placed target, String feedback, Location origin,
                        BlockFace facing, Design design, Throwable error) {
        if (!jobs.remove(id, job)) {
            // Cancelled.
            return;
        }
        job.end();
        Player player = Bukkit.getPlayer(id);
        if (error != null) {
            Throwable cause = error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
            if (cause instanceof BuildException) {
                fail(player, cause.getMessage());
                if (cause instanceof TooBigException tooBig && player != null) {
                    offerSize(player, new Oversized(model, idea, target, feedback, tooBig.size), maxSize());
                }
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
        if (target != null && !isLast(id, target)) {
            fail(player, "You removed that build while it was being improved, so nothing was placed.");
            return;
        }
        Blueprint blueprint = design.blueprint();
        try {
            long started = System.nanoTime();
            Set<BlockVector3> left;
            if (target == null) {
                left = place(id, origin.getWorld().getUID(), false, idea, design, inFrontOf(origin, facing, blueprint), null, 0);
            } else {
                // Later improvements must know about this change, or they might take it back.
                Idea wanted = feedback.isEmpty() ? idea
                        : new Idea(idea.description() + "\nLater change: " + feedback, idea.reference());
                left = place(id, target.world(), true, wanted, design, offset(target), history.last(id), 0);
            }
            report(id, "Placed \"" + blueprint.name() + "\": " + blueprint.parts() + " parts, "
                    + blueprint.voxels().size() + " blocks in "
                    + (System.nanoTime() - started) / 1_000_000 + " ms");
            Chat.built(player, blueprint.name(), player.hasPermission("builder.admin"));
            tellLeft(player, left);
            List<Blueprint.Replacement> replacements = blueprint.replacements();
            if (!replacements.isEmpty()) {
                // Debug already showed each one.
                Chat.replaced(player, replacements, !debugging.contains(id));
            }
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

    /**
     * Places a design, taking away {@code replaced} first if that isn't null, and forgets the player's newest
     * {@code forget} builds. Returns where blocks of the replaced build were left standing alone because they hold items.
     */
    private Set<BlockVector3> place(UUID id, UUID worldId, boolean improves, Idea idea, Design design, BlockVector3 offset,
                                    Placed replaced, int forget)
            throws BuildException, WorldEditException {
        World world = world(worldId);
        List<Blueprint.Voxel> voxels = design.blueprint().voxels();
        IntSummaryStatistics heights = voxels.stream().mapToInt(Blueprint.Voxel::y).summaryStatistics();
        if (heights.getMin() + offset.y() < world.getMinY() || heights.getMax() + offset.y() > world.getMaxY()) {
            throw new BuildException("There isn't enough height here: the build is "
                    + (heights.getMax() - heights.getMin() + 1) + " blocks tall.");
        }

        Map<BlockVector3, String> kept = Map.of();
        Set<BlockVector3> left = Set.of();
        if (replaced != null) {
            Set<BlockVector3> reused = voxels.stream().map(voxel -> at(offset, voxel)).collect(Collectors.toSet());
            kept = takeAway(id, replaced, reused);
            left = new LinkedHashSet<>(kept.keySet());
            left.removeAll(reused);
        }
        Map<BlockVector3, String> beforeKept = kept;
        Map<BaseBlock, String> texts = new HashMap<>();
        List<String> before = voxels.stream()
                .map(voxel -> at(offset, voxel))
                // Kept blocks belong to the build, so what was there before them is still what undo should bring back.
                .map(at -> beforeKept.containsKey(at) ? beforeKept.get(at)
                        : texts.computeIfAbsent(world.getFullBlock(at), BuildCommand::text))
                .toList();
        Placed build = new Placed(worldId, improves, idea, design, offset.x(), offset.y(), offset.z(), before);
        // Recorded before placing, so a build that fails halfway can still be undone.
        for (int i = 0; i < forget; i++) {
            history.pop(id);
        }
        history.push(id, build);
        putBlocks(build, kept.keySet());
        return left;
    }

    /** Places the build's blocks, except where {@code kept} blocks are. */
    private static void putBlocks(Placed build, Set<BlockVector3> kept) throws BuildException, WorldEditException {
        set(build, states(build), i -> !kept.contains(at(build, i)));
    }

    /** What each voxel looks like in the world. */
    private static List<BlockState> states(Placed build) {
        Map<BlockLook, BlockState> states = new HashMap<>();
        return build.design().blueprint().voxels().stream()
                .map(voxel -> states.computeIfAbsent(
                        new BlockLook(voxel.block(), voxel.flipX(), voxel.flipZ(), voxel.turns()), BlockLook::state))
                .toList();
    }

    /**
     * Restores the blocks that were there before the player's last build, except under newer builds and where blocks hold
     * items now. Returns where those are, with what was there before. {@code reused} is where the next version has blocks.
     */
    private Map<BlockVector3, String> takeAway(UUID id, Placed build, Set<BlockVector3> reused)
            throws BuildException, WorldEditException {
        BitSet covered = history.covered(id);
        Map<BlockVector3, String> kept = holdingItems(build, covered);
        for (Map.Entry<BlockVector3, String> entry : kept.entrySet()) {
            // Only one of the two can be there, and the other's contents would be gone for good.
            if (entry.getValue().contains("|") && !reused.contains(entry.getKey())) {
                throw new BuildException("Empty the container at " + coordinates(entry.getKey())
                        + " first. Something with its own contents was there before the build, and has to go back.");
            }
        }
        history.handDown(id);
        Map<String, BaseBlock> blocks = new HashMap<>();
        set(build, build.before().stream().map(text -> blocks.computeIfAbsent(text, BuildCommand::block)).toList(),
                i -> !covered.get(i) && !kept.containsKey(at(build, i)));
        return kept;
    }

    /** Where the build's space has chests and the like with items in them, and what was there before the build. */
    private static Map<BlockVector3, String> holdingItems(Placed build, BitSet covered) throws BuildException {
        World world = world(build.world());
        org.bukkit.World bukkit = BukkitAdapter.adapt(world);
        Map<Material, Boolean> canHoldItems = new HashMap<>();
        Map<BlockVector3, String> found = new LinkedHashMap<>();
        for (int i = 0; i < build.before().size(); i++) {
            if (covered.get(i)) {
                continue;
            }
            BlockVector3 at = at(build, i);
            Block block = bukkit.getBlockAt(at.x(), at.y(), at.z());
            // Looking inside every block of a big build would be slow.
            if (canHoldItems.computeIfAbsent(block.getType(),
                    type -> type.createBlockData().createBlockState() instanceof InventoryHolder)
                    && block.getState(false) instanceof InventoryHolder holder && !holder.getInventory().isEmpty()
                    // The same as before means the build never got this far.
                    && !text(world.getFullBlock(at)).equals(build.before().get(i))) {
                found.put(at, build.before().get(i));
            }
        }
        return found;
    }

    private static void tellLeft(Player player, Set<BlockVector3> left) {
        if (!left.isEmpty()) {
            Chat.info(player, "Left " + (left.size() == 1 ? "1 block" : left.size() + " blocks") + " in place, because of the items inside: "
                    + left.stream().limit(5).map(BuildCommand::coordinates).collect(Collectors.joining(", "))
                    + (left.size() > 5 ? " and more." : "."));
        }
    }

    private static String coordinates(BlockVector3 at) {
        return at.x() + " " + at.y() + " " + at.z();
    }

    private static void set(Placed build, List<? extends BlockStateHolder<?>> blocks, IntPredicate wanted)
            throws BuildException, WorldEditException {
        try (EditSession session = WorldEdit.getInstance().newEditSession(world(build.world()))) {
            for (int i = 0; i < blocks.size(); i++) {
                if (wanted.test(i)) {
                    session.setBlock(at(build, i), blocks.get(i));
                }
            }
        }
    }

    private static BlockVector3 at(BlockVector3 offset, Blueprint.Voxel voxel) {
        return offset.add(voxel.x(), voxel.y(), voxel.z());
    }

    private static BlockVector3 at(Placed build, int voxel) {
        return at(offset(build), build.design().blueprint().voxels().get(voxel));
    }

    private static BlockVector3 offset(Placed build) {
        return BlockVector3.at(build.x(), build.y(), build.z());
    }

    private static World world(UUID id) throws BuildException {
        org.bukkit.World world = Bukkit.getWorld(id);
        if (world == null) {
            throw new BuildException("The world this build is in isn't loaded.");
        }
        return BukkitAdapter.adapt(world);
    }

    /** The block and, for chests, signs and the like, what's in it: "minecraft:chest[...]|" and its NBT in base64. */
    private static String text(BaseBlock block) {
        LinCompoundTag contents = block.getNbt();
        // Not as readable text: WorldEdit can't always read back the text it writes.
        return block.toImmutableState().getAsString() + (contents == null ? ""
                : "|" + Base64.getEncoder().encodeToString(new LinRootEntry("", contents).writeToArray()));
    }

    private static BaseBlock block(String text) {
        String[] parts = text.split("\\|", 2);
        BlockState state = BukkitAdapter.adapt(Bukkit.createBlockData(parts[0]));
        if (parts.length == 1) {
            return state.toBaseBlock();
        }
        try {
            DataInputStream contents = new DataInputStream(new ByteArrayInputStream(Base64.getDecoder().decode(parts[1])));
            return state.toBaseBlock(LazyReference.computed(LinBinaryIO.readUsing(contents, LinRootEntry::readFrom).value()));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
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
        UUID id = player.getUniqueId();
        Placed build = history.last(id);
        if (build == null) {
            Chat.info(player, "Nothing to undo.");
            return;
        }
        try {
            Set<BlockVector3> left = new LinkedHashSet<>();
            boolean restored = undoLast(id, build, left);
            report(id, player.getName() + " undid " + (restored ? "their last improvement" : "their last build"));
            Chat.success(player, restored ? "Improvement removed. The version before it is back." : "Build removed.");
            tellLeft(player, left);
        } catch (BuildException e) {
            Chat.error(player, e.getMessage());
        } catch (WorldEditException | RuntimeException e) {
            plugin.getLogger().log(Level.SEVERE, "Undoing the build failed", e);
            Chat.error(player, "Something broke while undoing: " + e + ". Details are in the console.");
        }
    }

    /** Returns whether an earlier version of the same build was put back. Adds where blocks were left because they hold items. */
    private boolean undoLast(UUID id, Placed build, Set<BlockVector3> left) throws BuildException, WorldEditException {
        Placed earlier = build.improves() ? history.beforeLast(id) : null;
        if (earlier == null) {
            left.addAll(takeAway(id, build, Set.of()).keySet());
            history.pop(id);
            return false;
        }
        // Placed anew, because the blocks around and below it may have changed since.
        left.addAll(place(id, earlier.world(), earlier.improves(), earlier.idea(), earlier.design(), offset(earlier), build, 2));
        return true;
    }

    @Command(name = "save", permission = "builder.admin", description = "Save your last build as an object")
    public void save(Player player, String[] name) {
        UUID id = player.getUniqueId();
        Placed build = history.last(id);
        if (build == null) {
            Chat.info(player, "Nothing to save yet.");
            return;
        }
        if (name.length != 1 || !name[0].matches("[A-Za-z0-9_-]{1,40}")) {
            Chat.info(player, "Give it a name without spaces: /build save <name>. Letters, numbers, - and _ work.");
            return;
        }
        String file = name[0].toLowerCase(Locale.ROOT);
        Clipboard copy;
        try {
            copy = copy(build);
        } catch (BuildException e) {
            Chat.error(player, e.getMessage());
            return;
        } catch (WorldEditException | RuntimeException e) {
            plugin.getLogger().log(Level.SEVERE, "Copying the build failed", e);
            Chat.error(player, "Something broke while copying the build: " + e + ". Details are in the console.");
            return;
        }
        Thread.startVirtualThread(() -> {
            String problem = null;
            try {
                objects.save(file, copy);
                report(id, player.getName() + " saved \"" + build.design().blueprint().name() + "\" as " + file + ".schem");
            } catch (BuildException e) {
                problem = e.getMessage();
            } catch (IOException | RuntimeException e) {
                plugin.getLogger().log(Level.WARNING, "Saving " + file + ".schem failed", e);
                problem = "Couldn't save " + file + ".schem: " + e.getMessage();
            }
            String error = problem;
            onMainThread(() -> {
                if (error == null) {
                    Chat.saved(player, file);
                } else {
                    Chat.error(player, error);
                }
            });
        });
    }

    /** The build as it is in the world now, with the player's own changes. */
    private static Clipboard copy(Placed build) throws BuildException, WorldEditException {
        World world = world(build.world());
        BlockVector3 min = null, max = null;
        for (Blueprint.Voxel voxel : build.design().blueprint().voxels()) {
            BlockVector3 at = BlockVector3.at(voxel.x(), voxel.y(), voxel.z());
            min = min == null ? at : min.getMinimum(at);
            max = max == null ? at : max.getMaximum(at);
        }
        CuboidRegion space = new CuboidRegion(world, min.add(offset(build)), max.add(offset(build)));
        Clipboard copy = new BlockArrayClipboard(space);
        // shortcut: copied in one go on the main thread. Spread it over ticks if saving builds near 256 blocks wide freezes the server.
        ForwardExtentCopy job = new ForwardExtentCopy(world, space, copy, space.getMinimumPoint());
        job.setCopyingEntities(false);
        Operations.complete(job);
        return copy;
    }

    /** The colour a map shows for this block, which is close to its average colour. */
    static int colour(String block) {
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
