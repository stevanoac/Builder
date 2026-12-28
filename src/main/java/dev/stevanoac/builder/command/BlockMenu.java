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
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.List;
import java.util.UUID;
import java.util.function.Function;

/** The chest window for choosing other blocks where the AI's own couldn't be used. */
final class BlockMenu {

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
        String json = build.design().json();
        ChestWindow window = new ChestWindow((shown.size() + ROW - 1) / ROW * ROW, Component.text("Replaced Blocks"), null);
        for (Blueprint.Replacement one : shown) {
            window.put(shown.indexOf(one), item(one.used(), Component.text("Used instead of " + one.wanted()), Component.empty(),
                            ChestWindow.value("Blocks", Component.text(one.count(), Chat.GO)), Component.empty(),
                            ChestWindow.hint("Left Click", "Pick Another")),
                    click -> choose(player, json, one.wanted(), names.suggest(one.wanted(), MOST)));
        }
        window.open(player);
    }

    private void choose(Player player, String json, String wanted, List<String> blocks) {
        ChestWindow window = new ChestWindow(6 * ROW, Component.text("Instead Of " + wanted), own -> {
            String block = own.getKey().getKey();
            if (!own.isBlock() || own.isAir() || BlockNames.forbidden(block)) {
                Chat.info(player, "That can't be used in a build.");
                return;
            }
            pick(player, json, wanted, block);
        });
        for (int i = 0; i < blocks.size(); i++) {
            String block = blocks.get(i);
            window.put(i, item(block, ChestWindow.hint("Left Click", "Use This Block")), click -> pick(player, json, wanted, block));
        }
        window.put(MOST, ChestWindow.named(Material.ARROW, Component.text("Back")), click -> open(player));
        window.put(MOST + 4, ChestWindow.named(Material.CHEST, Component.text("Your Own Blocks"),
                Component.text("Click one in your inventory below to use it")), null);
        window.put(MOST + 8, ChestWindow.named(Material.NAME_TAG, Component.text("Search"), Component.text("Find a block by name"),
                        Component.empty(), ChestWindow.hint("Left Click", "Type A Name")),
                click -> search(player, json, wanted, window));
        window.open(player);
    }

    private void search(Player player, String json, String wanted, ChestWindow from) {
        ActionButton find = ActionButton.builder(Component.text("Search")).action(DialogAction.customClick(
                (answer, who) -> later(() -> {
                    String text = answer.getText("name");
                    if (!player.isOnline() || text == null) {
                        return;
                    }
                    List<String> found = names.search(text, MOST);
                    if (found.isEmpty()) {
                        Chat.info(player, "No block is called anything like \"" + text + "\".");
                        found = names.suggest(wanted, MOST);
                    }
                    choose(player, json, wanted, found);
                }), ClickCallback.Options.builder().build())).build();
        ActionButton back = ActionButton.builder(Component.text("Back")).action(DialogAction.customClick(
                (answer, who) -> later(() -> from.open(player)), ClickCallback.Options.builder().build())).build();
        player.closeInventory();
        player.showDialog(Dialog.create(factory -> factory.empty()
                .base(DialogBase.builder(Component.text("Instead Of " + wanted))
                        .inputs(List.of(DialogInput.text("name", Component.text("Block Name")).maxLength(50).build())).build())
                .type(DialogType.confirmation(find, back))));
    }

    private void pick(Player player, String json, String wanted, String block) {
        Placed build = lastBuild.apply(player.getUniqueId());
        if (build == null || !build.design().json().equals(json)) {
            player.closeInventory();
            Chat.info(player, "That isn't your last build anymore, so its blocks can't be changed.");
            return;
        }
        swap.swap(player, wanted, block);
        open(player);
    }

    private void later(Runnable task) {
        if (plugin.isEnabled()) {
            Bukkit.getScheduler().runTask(plugin, task);
        }
    }

    private static ItemStack item(String block, Component... about) {
        return ChestWindow.about(new ItemStack(icon(block)), about);
    }

    static Material icon(String block) {
        // Some blocks, such as wall torches, have no item of their own.
        Material material = Bukkit.createBlockData(block).getPlacementMaterial();
        return material.isItem() && !material.isAir() ? material : Material.PAPER;
    }
}
