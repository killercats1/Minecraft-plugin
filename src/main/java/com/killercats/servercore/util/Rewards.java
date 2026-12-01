package com.killercats.servercore.util;

import com.killercats.servercore.ServerCore;
import com.killercats.servercore.crates.Crate;
import com.killercats.servercore.economy.TransactionType;
import org.bukkit.Bukkit;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;

/**
 * Shared reward block used by quests and playtime milestones:
 * <pre>
 * reward:
 *   money: 0
 *   keys: {vote: 1}
 *   commands: ['give {player} diamond 1']
 * </pre>
 * Crate keys go through ServerCore's own crates, so rewards can avoid printing new money.
 */
public final class Rewards {

    private Rewards() {
    }

    /** Gives the reward and returns a short human-readable summary such as "$100, 1x Vote Crate key". */
    public static String give(ServerCore plugin, Player player, ConfigurationSection reward, TransactionType type, String details) {
        List<String> parts = new ArrayList<String>();
        if (reward == null) {
            return "";
        }
        double money = Money.round(reward.getDouble("money", 0));
        if (money > 0) {
            if (plugin.economyReady() && plugin.economy().deposit(player, money)) {
                plugin.transactions().log(type, player.getUniqueId(), null, money, Text.trim(details, 200));
                parts.add(Money.format(money));
            } else {
                plugin.getLogger().warning("Could not pay " + Money.format(money) + " to " + player.getName() + " (economy unavailable).");
            }
        }
        ConfigurationSection keys = reward.getConfigurationSection("keys");
        if (keys != null) {
            for (String crateId : keys.getKeys(false)) {
                int amount = keys.getInt(crateId, 0);
                if (amount <= 0) {
                    continue;
                }
                Crate crate = plugin.crates() == null ? null : plugin.crates().get(crateId);
                if (crate == null) {
                    plugin.getLogger().warning("Reward for " + player.getName() + " names an unknown crate '" + crateId + "'.");
                    continue;
                }
                plugin.crates().addKeys(player.getUniqueId(), crate.id, amount);
                parts.add(amount + "x " + crate.name + Text.color("&r") + " key" + (amount == 1 ? "" : "s"));
            }
        }
        for (String command : reward.getStringList("commands")) {
            if (command == null || command.trim().isEmpty()) {
                continue;
            }
            String line = Text.replace(command.trim(), "player", player.getName(), "uuid", player.getUniqueId());
            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), line.startsWith("/") ? line.substring(1) : line);
        }
        String label = reward.getString("label", "");
        if (label != null && !label.isEmpty()) {
            parts.add(Text.color(label));
        }
        StringBuilder sb = new StringBuilder();
        for (String part : parts) {
            if (sb.length() > 0) {
                sb.append(Text.color("&7, &f"));
            }
            sb.append(part);
        }
        return sb.toString();
    }

    /** Describes a reward without giving it (for menus). */
    public static String describe(ServerCore plugin, ConfigurationSection reward) {
        if (reward == null) {
            return "";
        }
        List<String> parts = new ArrayList<String>();
        double money = reward.getDouble("money", 0);
        if (money > 0) {
            parts.add(Money.format(money));
        }
        ConfigurationSection keys = reward.getConfigurationSection("keys");
        if (keys != null) {
            for (String crateId : keys.getKeys(false)) {
                int amount = keys.getInt(crateId, 0);
                Crate crate = plugin.crates() == null ? null : plugin.crates().get(crateId);
                if (amount > 0) {
                    parts.add(amount + "x " + (crate == null ? crateId : crate.name + Text.color("&r")) + " key" + (amount == 1 ? "" : "s"));
                }
            }
        }
        String label = reward.getString("label", "");
        if (label != null && !label.isEmpty()) {
            parts.add(Text.color(label));
        }
        StringBuilder sb = new StringBuilder();
        for (String part : parts) {
            if (sb.length() > 0) {
                sb.append(Text.color("&7, &f"));
            }
            sb.append(part);
        }
        return sb.toString();
    }
}
