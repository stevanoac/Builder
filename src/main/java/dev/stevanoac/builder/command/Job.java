package dev.stevanoac.builder.command;

import dev.stevanoac.builder.ai.Progress.Step;
import dev.stevanoac.builder.chat.Chat;
import dev.stevanoac.builder.error.BuildException;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/** A build being designed: its live progress above the hotbar, and a way to stop it. */
final class Job {

    private static final int DELAY = 10;

    private final JavaPlugin plugin;
    private final UUID player;
    private final long started = System.nanoTime();
    private final String model;
    private final BukkitTask timer;
    private volatile Step step = Step.PREPARING;
    private volatile String detail = "";
    private boolean bright, ended;
    /** What is still to be said first, or null once that is done. */
    private Deque<Component> intro;
    private final List<Runnable> held = new ArrayList<>();
    private volatile boolean cancelled;
    private volatile CompletableFuture<String> request;

    Job(JavaPlugin plugin, UUID player, String model) {
        this.plugin = plugin;
        this.player = player;
        this.model = model;
        timer = Bukkit.getScheduler().runTaskTimer(plugin, this::show, 0, 10);
    }

    /** Sends the lines one by one with a short wait in between. */
    void introduce(List<Component> lines) {
        intro = new ArrayDeque<>(lines);
        sayNext();
    }

    private void sayNext() {
        if (ended) {
            return;
        }
        Component line = intro.poll();
        if (line == null) {
            release();
            return;
        }
        Player online = Bukkit.getPlayer(player);
        if (online != null) {
            online.sendMessage(line);
        }
        Bukkit.getScheduler().runTaskLater(plugin, this::sayNext, DELAY);
    }

    /** Sends other messages after the introduction, so they don't end up in the middle of it. */
    void say(Runnable message) {
        if (intro == null) {
            message.run();
        } else {
            held.add(message);
        }
    }

    private void release() {
        intro = null;
        held.forEach(Runnable::run);
        held.clear();
    }

    /** Safe from any thread. */
    void step(Step step, String detail) {
        this.step = step;
        this.detail = detail;
    }

    /** Sends the request, unless the job was cancelled first. */
    CompletableFuture<String> send(Supplier<CompletableFuture<String>> design) {
        if (cancelled) {
            return CompletableFuture.failedFuture(new BuildException("Cancelled."));
        }
        CompletableFuture<String> sent = design.get();
        request = sent;
        // Cancelled in between.
        if (cancelled) {
            sent.cancel(true);
        }
        return sent;
    }

    void cancel() {
        cancelled = true;
        CompletableFuture<String> sent = request;
        if (sent != null) {
            sent.cancel(true);
        }
        end();
    }

    /** Removes the progress. */
    void end() {
        timer.cancel();
        ended = true;
        release();
        Player online = Bukkit.getPlayer(player);
        if (online != null) {
            online.sendActionBar(Component.empty());
        }
    }

    private void show() {
        long seconds = (System.nanoTime() - started) / 1_000_000_000;
        bright = !bright;
        // Looked up every time, so it comes back when the player rejoins.
        Player online = Bukkit.getPlayer(player);
        if (online != null) {
            // It fades after a few seconds, so it is sent again even if nothing changed.
            Chat.progress(online, step, detail, model, seconds, bright);
        }
    }
}
