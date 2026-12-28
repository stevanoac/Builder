package dev.stevanoac.builder.command;

import dev.stevanoac.builder.chat.Chat;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Stream;

/** A chest whose items are buttons. */
final class ChestWindow implements InventoryHolder {

    private final Inventory inventory;
    private final Consumer<ClickType>[] clicks;
    private final Consumer<Material> own;

    /** {@code own} gets what the player clicks in their own inventory below, or is null. */
    @SuppressWarnings("unchecked")
    ChestWindow(int size, Component title, Consumer<Material> own) {
        this.own = own;
        clicks = new Consumer[size];
        inventory = Bukkit.createInventory(this, size, title);
    }

    /** {@code click} may be null. It runs just after the click, when windows can be opened again. */
    void put(int slot, ItemStack item, Consumer<ClickType> click) {
        inventory.setItem(slot, item);
        clicks[slot] = click;
    }

    void clear() {
        inventory.clear();
        Arrays.fill(clicks, null);
    }

    void open(Player player) {
        player.openInventory(inventory);
    }

    @Override
    public Inventory getInventory() {
        return inventory;
    }

    /** Every item reads the same: its name, a grey description right below, then a gap, its value, a gap, and what clicks do. */
    static ItemStack named(Material material, Component name, Component... about) {
        ItemStack item = new ItemStack(material);
        item.editMeta(meta -> meta.itemName(name));
        return about(item, about);
    }

    static ItemStack about(ItemStack item, Component... lines) {
        item.lore(Stream.of(lines).map(line -> line.colorIfAbsent(NamedTextColor.GRAY)
                .decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE)).toList());
        return item;
    }

    /** {@code how} is the click, such as "Left Click". */
    static Component hint(String how, String what) {
        return Component.text().append(Component.text(how + ": ", Chat.CHANGE)).append(Component.text(what, NamedTextColor.WHITE)).build();
    }

    static Component value(String name, Component value) {
        return Component.text().append(Component.text(name + ": ", NamedTextColor.WHITE)).append(value).build();
    }

    /** In short lines, because the text of an item isn't wrapped and would run off the screen. */
    static List<Component> wrapped(String text) {
        return text.replaceAll("(.{1,45})(?:\\s+|$)", "$1\n").lines().map(line -> Chat.text(line, NamedTextColor.GRAY)).toList();
    }

    /** Closes every window, because without the plugin its items could be taken out. */
    static void closeAll() {
        for (Player player : List.copyOf(Bukkit.getOnlinePlayers())) {
            if (player.getOpenInventory().getTopInventory().getHolder(false) instanceof ChestWindow) {
                player.closeInventory();
            }
        }
    }

    /** Handles the clicks in every window. */
    record Clicks(JavaPlugin plugin) implements Listener {

        @EventHandler
        public void onClick(InventoryClickEvent event) {
            if (!(event.getView().getTopInventory().getHolder(false) instanceof ChestWindow window)) {
                return;
            }
            event.setCancelled(true);
            int slot = event.getRawSlot();
            ClickType type = event.getClick();
            ItemStack item = event.getCurrentItem();
            Runnable task = null;
            if (slot >= 0 && slot < window.clicks.length) {
                Consumer<ClickType> click = window.clicks[slot];
                // A double click also arrives as two single ones.
                task = click == null || type == ClickType.DOUBLE_CLICK ? null : () -> click.accept(type);
            } else if (window.own != null && item != null && !item.isEmpty()) {
                Material material = item.getType();
                task = () -> window.own.accept(material);
            }
            if (task != null) {
                Bukkit.getScheduler().runTask(plugin, task);
            }
        }

        @EventHandler
        public void onDrag(InventoryDragEvent event) {
            if (event.getView().getTopInventory().getHolder(false) instanceof ChestWindow) {
                event.setCancelled(true);
            }
        }
    }
}
