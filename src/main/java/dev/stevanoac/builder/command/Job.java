package dev.stevanoac.builder.command;

import dev.stevanoac.builder.error.BuildException;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/** A build being designed: its progress bar, and a way to stop it. */
final class Job {

    private final UUID player;
    private final long started = System.nanoTime();
    // Always full: the AI doesn't say how much is left.
    private final BossBar bar = BossBar.bossBar(Component.empty(), 1, BossBar.Color.BLUE, BossBar.Overlay.PROGRESS);
    private final BukkitTask timer;
    private volatile String step = "Preparing";
    private volatile boolean cancelled;
    private volatile CompletableFuture<String> request;

    Job(JavaPlugin plugin, UUID player) {
        this.player = player;
        timer = Bukkit.getScheduler().runTaskTimer(plugin, this::show, 0, 20);
    }

    /** Safe from any thread. */
    void step(String step) {
        this.step = step;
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

    /** Removes the progress bar. */
    void end() {
        timer.cancel();
        Player online = Bukkit.getPlayer(player);
        if (online != null) {
            online.hideBossBar(bar);
        }
    }

    private void show() {
        long seconds = (System.nanoTime() - started) / 1_000_000_000;
        bar.name(Component.text("%s  %d:%02d".formatted(step, seconds / 60, seconds % 60)));
        // Looked up every time, so the bar comes back when the player rejoins.
        Player online = Bukkit.getPlayer(player);
        if (online != null) {
            online.showBossBar(bar);
        }
    }
}
