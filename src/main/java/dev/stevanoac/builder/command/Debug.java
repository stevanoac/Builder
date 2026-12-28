package dev.stevanoac.builder.command;

import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/** Who has debug on. Kept with the player, so it stays after rejoining and restarts. */
public record Debug(NamespacedKey key) {

    public Debug(JavaPlugin plugin) {
        this(new NamespacedKey(plugin, "debug"));
    }

    boolean on(Player player) {
        return player.getPersistentDataContainer().has(key);
    }

    void set(Player player, boolean on) {
        if (on) {
            player.getPersistentDataContainer().set(key, PersistentDataType.BOOLEAN, true);
        } else {
            player.getPersistentDataContainer().remove(key);
        }
    }
}
