package dev.stevanoac.builder.command;

import dev.stevanoac.builder.chat.Chat;
import dev.stevanoac.builder.design.BlockNames;
import dev.stevanoac.builder.design.Blueprint;
import dev.stevanoac.builder.storage.Placed;
import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickCallback;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Stream;

/** The chest window for choosing other blocks where the AI's own couldn't be used. */
final class BlockMenu implements Listener {

    /** Changes every block that stands in for {@code wanted} in the player's newest build. */
    interface Swap {
        void swap(Player player, String wanted, String block);
    }

    private static final int ROW = 9;
    private static final int MOST = 5 * ROW;

    private final JavaPlugin plugin;
    private final BlockNames names;
    private final Function<UUID, Placed> lastBuild;
    private final Swap swap;

    BlockMenu(JavaPlugin plugin, BlockNames names, Function<UUID, Placed> lastBuild, Swap swap) {
        this.plugin = plugin;
        this.names = names;
        this.lastBuild = lastBuild;
        this.swap = swap;
    }

    /** One open window. {@code wanted} is null in the list of replacements. {@code json} tells which build it is about. */
    private static final class Window implements InventoryHolder {
        final String json, wanted;
        final Runnable[] clicks;
        final Inventory inventory;

        Window(String json, String wanted, int size, Component title) {
            this.json = json;
            this.wanted = wanted;
            clicks = new Runnable[size];
            inventory = Bukkit.createInventory(this, size, title);
        }

        void put(int slot, ItemStack item, Runnable click) {
            inventory.setItem(slot, item);
            clicks[slot] = click;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    void open(Player player) {
        Placed build = lastBuild.apply(player.getUniqueId());
        List<Blueprint.Replacement> all = build == null ? List.of() : build.design().blueprint().replacements();
        if (all.isEmpty()) {
            player.closeInventory();
            Chat.info(player, build == null ? "Nothing built yet." : "Your last build has no replaced blocks.");
            return;
        }
        // shortcut: shows the 54 most common ones. Add pages if a design ever has more wrong names.
        List<Blueprint.Replacement> shown = all.subList(0, Math.min(6 * ROW, all.size()));
        Window window = new Window(build.design().json(), null, (shown.size() + ROW - 1) / ROW * ROW, Component.text("Replaced blocks"));
        for (Blueprint.Replacement one : shown) {
            window.put(shown.indexOf(one), item(one.used(), "instead of " + one.wanted(),
                            one.count() == 1 ? "1 block" : one.count() + " blocks", "Click to change"),
                    () -> choose(player, window.json, one.wanted(), names.suggest(one.wanted(), MOST)));
        }
        player.openInventory(window.inventory);
    }

    private void choose(Player player, String json, String wanted, List<String> blocks) {
        Window window = new Window(json, wanted, 6 * ROW, Component.text("Instead of " + wanted));
        for (int i = 0; i < blocks.size(); i++) {
            String block = blocks.get(i);
            window.put(i, item(block), () -> pick(player, window, block));
        }
        window.put(MOST, named(Material.ARROW, "Back"), () -> open(player));
        window.put(MOST + 4, named(Material.CHEST, "Your own blocks", "Click one in your inventory below to use it"), null);
        window.put(MOST + 8, named(Material.NAME_TAG, "Search", "Find a block by name"), () -> search(player, window));
        player.openInventory(window.inventory);
    }

    private void search(Player player, Window from) {
        ActionButton find = ActionButton.builder(Component.text("Search")).action(DialogAction.customClick(
                (answer, who) -> later(() -> {
                    String text = answer.getText("name");
                    if (!player.isOnline() || text == null) {
                        return;
                    }
                    List<String> found = names.search(text, MOST);
                    if (found.isEmpty()) {
                        Chat.info(player, "No block is called anything like \"" + text + "\".");
                        found = names.suggest(from.wanted, MOST);
                    }
                    choose(player, from.json, from.wanted, found);
                }), ClickCallback.Options.builder().build())).build();
        ActionButton back = ActionButton.builder(Component.text("Back")).action(DialogAction.customClick(
                (answer, who) -> later(() -> player.openInventory(from.inventory)), ClickCallback.Options.builder().build())).build();
        player.closeInventory();
        player.showDialog(Dialog.create(factory -> factory.empty()
                .base(DialogBase.builder(Component.text("Instead of " + from.wanted))
                        .inputs(List.of(DialogInput.text("name", Component.text("Block name")).maxLength(50).build())).build())
                .type(DialogType.confirmation(find, back))));
    }

    private void pick(Player player, Window window, String block) {
        Placed build = lastBuild.apply(player.getUniqueId());
        if (build == null || !build.design().json().equals(window.json)) {
            player.closeInventory();
            Chat.info(player, "That isn't your last build anymore, so its blocks can't be changed.");
            return;
        }
        swap.swap(player, window.wanted, block);
        open(player);
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder(false) instanceof Window window)
                || !(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        event.setCancelled(true);
        int slot = event.getRawSlot();
        if (slot >= 0 && slot < window.clicks.length) {
            // Windows can't be opened or closed while a click is being handled.
            if (window.clicks[slot] != null) {
                later(window.clicks[slot]);
            }
            return;
        }
        ItemStack own = event.getCurrentItem();
        if (window.wanted != null && own != null && !own.isEmpty()) {
            String block = own.getType().getKey().getKey();
            if (!own.getType().isBlock() || own.getType().isAir() || BlockNames.forbidden(block)) {
                Chat.info(player, "That can't be used in a build.");
                return;
            }
            later(() -> pick(player, window, block));
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder(false) instanceof Window) {
            event.setCancelled(true);
        }
    }

    /** Closes every window, because without the plugin its items could be taken out. */
    void close() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (player.getOpenInventory().getTopInventory().getHolder(false) instanceof Window) {
                player.closeInventory();
            }
        }
    }

    private void later(Runnable task) {
        if (plugin.isEnabled()) {
            Bukkit.getScheduler().runTask(plugin, task);
        }
    }

    private static ItemStack item(String block, String... about) {
        // Some blocks, such as wall torches, have no item of their own.
        Material material = Bukkit.createBlockData(block).getPlacementMaterial();
        ItemStack item = new ItemStack(material.isItem() && !material.isAir() ? material : Material.PAPER);
        lore(item, about);
        return item;
    }

    private static ItemStack named(Material material, String name, String... about) {
        ItemStack item = new ItemStack(material);
        item.editMeta(meta -> meta.itemName(Component.text(name)));
        lore(item, about);
        return item;
    }

    private static void lore(ItemStack item, String... lines) {
        item.lore(Stream.of(lines).map(line -> (Component) Component.text(line, NamedTextColor.GRAY)
                .decoration(TextDecoration.ITALIC, false)).toList());
    }
}
