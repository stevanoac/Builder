package dev.stevanoac.builder.command;

import dev.stevanoac.builder.ai.Progress.Step;
import dev.stevanoac.builder.chat.Chat;
import dev.stevanoac.builder.error.BuildException;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/** A build being designed: its live progress above the hotbar, and a way to stop it. */
final class Job {

    private final UUID player;
    private final long started = System.nanoTime();
    private final String model;
    private final BukkitTask timer;
    private volatile Step step = Step.PREPARING;
    private volatile String detail = "";
    private boolean bright;
    private volatile boolean cancelled;
    private volatile CompletableFuture<String> request;

    Job(JavaPlugin plugin, UUID player, String model) {
        this.player = player;
        this.model = model;
        timer = Bukkit.getScheduler().runTaskTimer(plugin, this::show, 0, 10);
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
