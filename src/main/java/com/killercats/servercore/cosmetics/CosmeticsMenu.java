package com.killercats.servercore.cosmetics;

import com.killercats.servercore.ServerCore;
import com.killercats.servercore.gui.Menu;
import com.killercats.servercore.util.ItemBuilder;
import com.killercats.servercore.util.Money;
import com.killercats.servercore.util.Sounds;
import com.killercats.servercore.util.Text;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;

/** /cosmetics: pick a category, then buy or equip. */
public final class CosmeticsMenu extends Menu {

    public CosmeticsMenu(ServerCore plugin, CosmeticsManager cosmetics, Player viewer) {
        super(plugin.messages().get("cosmetics.menu-title"), 3);
        for (int i = 0; i < inventory.getSize(); i++) {
            set(i, ItemBuilder.filler(), null);
        }
        int[] slots = {11, 13, 15};
        Cosmetic.Category[] categories = Cosmetic.Category.values();
        for (int i = 0; i < categories.length; i++) {
            Cosmetic.Category category = categories[i];
            String base = "cosmetics.category." + category.configKey;
            set(slots[i], new ItemBuilder(category.icon, 1, category == Cosmetic.Category.COLOR ? (short) 12 : 0)
                            .name(plugin.messages().get(base + ".name"))
                            .lore(plugin.messages().getList("cosmetics.category-lore", "count", cosmetics.items(category).size())).hideFlags().build(),
                    (player, event) -> reopen(plugin, player, () -> new CategoryMenu(plugin, cosmetics, category, player)));
        }
        set(22, new ItemBuilder(Material.GOLD_INGOT).name(plugin.messages().get("cosmetics.balance",
                "amount", plugin.economyReady() ? Money.format(plugin.economy().balance(viewer)) : "?")).build(), null);
    }

    interface MenuFactory {
        Menu create();
    }

    /** Opening a menu from inside a click is unreliable on 1.8, so wait a tick. */
    static void reopen(ServerCore plugin, Player player, MenuFactory factory) {
        player.closeInventory();
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (player.isOnline()) {
                factory.create().open(player);
            }
        });
    }

    /** Every cosmetic of one category. */
    static final class CategoryMenu extends Menu {

        private final ServerCore plugin;
        private final CosmeticsManager cosmetics;
        private final Cosmetic.Category category;
        private String confirming;

        CategoryMenu(ServerCore plugin, CosmeticsManager cosmetics, Cosmetic.Category category, Player player) {
            super(plugin.messages().get("cosmetics.category." + category.configKey + ".title"), 6);
            this.plugin = plugin;
            this.cosmetics = cosmetics;
            this.category = category;
            draw(player);
        }

        private void draw(Player player) {
            clear();
            int slot = 0;
            for (Cosmetic cosmetic : cosmetics.items(category).values()) {
                if (slot >= 45) {
                    break;
                }
                boolean owned = cosmetics.owns(player, cosmetic);
                boolean active = owned && cosmetics.isActive(player, cosmetic);
                boolean locked = !owned && !cosmetic.permission.isEmpty() && !player.hasPermission(cosmetic.permission);
                String loreKey = active ? "cosmetics.lore-active" : owned ? "cosmetics.lore-owned"
                        : locked ? "cosmetics.lore-locked" : cosmetic.id.equals(confirming) ? "cosmetics.lore-confirm" : "cosmetics.lore-buy";
                List<String> lore = new ArrayList<String>();
                if (category == Cosmetic.Category.TAG) {
                    lore.add(plugin.messages().get("cosmetics.preview-tag", "tag", Text.color(cosmetic.value), "player", player.getName()));
                } else if (category == Cosmetic.Category.COLOR) {
                    lore.add(plugin.messages().get("cosmetics.preview-color", "color", Text.color(cosmetic.value)));
                }
                lore.addAll(plugin.messages().getList(loreKey, "price", CosmeticsManager.price(cosmetic)));
                ItemBuilder item = new ItemBuilder(cosmetic.icon, 1, cosmetic.iconData).name(cosmetic.name).lore(lore).hideFlags();
                if (active) {
                    item = new ItemBuilder(glow(item.build()));
                }
                set(slot++, item.build(), (p, event) -> click(p, cosmetic));
            }
            if (slot == 0) {
                set(22, new ItemBuilder(Material.BARRIER).name(plugin.messages().get("cosmetics.empty")).build(), null);
            }
            for (int i = 45; i < 54; i++) {
                set(i, ItemBuilder.filler(), null);
            }
            set(45, new ItemBuilder(Material.ARROW).name(plugin.messages().get("cosmetics.back")).build(),
                    (p, event) -> reopen(plugin, p, () -> new CosmeticsMenu(plugin, cosmetics, p)));
            set(49, new ItemBuilder(Material.BARRIER).name(plugin.messages().get("cosmetics.remove")).build(), (p, event) -> {
                cosmetics.clear(p, category);
                plugin.messages().send(p, "cosmetics.removed");
                draw(p);
            });
            set(53, new ItemBuilder(Material.GOLD_INGOT).name(plugin.messages().get("cosmetics.balance",
                    "amount", plugin.economyReady() ? Money.format(plugin.economy().balance(player)) : "?")).build(), null);
        }

        private void click(Player player, Cosmetic cosmetic) {
            String result;
            if (cosmetics.owns(player, cosmetic)) {
                result = cosmetics.toggle(player, cosmetic);
            } else if (!cosmetic.id.equals(confirming)) {
                // First click on something not owned only asks for confirmation, so a misclick costs nothing.
                confirming = cosmetic.id;
                draw(player);
                return;
            } else {
                confirming = null;
                result = cosmetics.buy(player, cosmetic);
                Sounds.play(player, plugin.getConfig().getString(result.equals("cosmetics.bought") ? "sounds.success" : "sounds.error",
                        result.equals("cosmetics.bought") ? "LEVEL_UP" : "VILLAGER_NO"));
            }
            plugin.messages().send(player, result, "cosmetic", Text.color(cosmetic.name), "price", CosmeticsManager.price(cosmetic));
            draw(player);
        }

        private static org.bukkit.inventory.ItemStack glow(org.bukkit.inventory.ItemStack item) {
            item.addUnsafeEnchantment(org.bukkit.enchantments.Enchantment.DURABILITY, 1);
            return item;
        }
    }
}
