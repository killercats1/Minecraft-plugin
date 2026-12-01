package com.killercats.servercore.quests;

import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.logging.Logger;

/** One quest from config.yml (quests.pool.<id>). */
public final class Quest {

    public enum Type {
        BREAK(Material.DIAMOND_PICKAXE),
        PLACE(Material.BRICK),
        KILL(Material.IRON_SWORD),
        FISH(Material.FISHING_ROD),
        CRAFT(Material.WORKBENCH),
        WALK(Material.LEATHER_BOOTS),
        PLAYTIME(Material.WATCH);

        final Material icon;

        Type(Material icon) {
            this.icon = icon;
        }
    }

    public enum Period {
        DAILY, WEEKLY
    }

    public final String id;
    public final Type type;
    public final Period period;
    public final String name;
    public final int amount;
    /** Upper-case material / entity names; empty means anything counts. */
    public final List<String> targets;
    public final Material icon;
    public final ConfigurationSection reward;

    private Quest(String id, Type type, Period period, String name, int amount, List<String> targets, Material icon, ConfigurationSection reward) {
        this.id = id;
        this.type = type;
        this.period = period;
        this.name = name;
        this.amount = amount;
        this.targets = targets;
        this.icon = icon;
        this.reward = reward;
    }

    public boolean matches(String target) {
        if (targets.isEmpty()) {
            return true;
        }
        return target != null && targets.contains(target.toUpperCase(Locale.ROOT));
    }

    /** Parses a quest, or returns null (with a warning) when the entry is invalid. */
    static Quest parse(String id, ConfigurationSection c, Logger log) {
        Type type;
        Period period;
        try {
            type = Type.valueOf(c.getString("type", "").toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            log.warning("quests.pool." + id + ": unknown type '" + c.getString("type") + "'. Use BREAK, PLACE, KILL, FISH, CRAFT, WALK or PLAYTIME.");
            return null;
        }
        try {
            period = Period.valueOf(c.getString("period", "daily").toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            log.warning("quests.pool." + id + ": period must be daily or weekly.");
            return null;
        }
        int amount = c.getInt("amount", 0);
        if (amount <= 0) {
            log.warning("quests.pool." + id + ": amount must be above 0.");
            return null;
        }
        List<String> targets = new ArrayList<String>();
        if (c.isList("target")) {
            for (String t : c.getStringList("target")) {
                targets.add(t.trim().toUpperCase(Locale.ROOT));
            }
        } else {
            String t = c.getString("target", "");
            if (t != null && !t.trim().isEmpty() && !t.trim().equalsIgnoreCase("ANY")) {
                targets.add(t.trim().toUpperCase(Locale.ROOT));
            }
        }
        Material icon = type.icon;
        String iconName = c.getString("icon", "");
        if (iconName != null && !iconName.isEmpty()) {
            Material parsed = Material.matchMaterial(iconName);
            if (parsed != null) {
                icon = parsed;
            } else {
                log.warning("quests.pool." + id + ": unknown icon '" + iconName + "'.");
            }
        } else if (targets.size() == 1 && (type == Type.BREAK || type == Type.PLACE || type == Type.CRAFT)) {
            Material target = Material.matchMaterial(targets.get(0));
            // Only solid blocks are safe as menu icons; things like crops have no item form on 1.8.
            if (target != null && (type == Type.CRAFT || target.isSolid())) {
                icon = target;
            }
        }
        return new Quest(id, type, period, c.getString("name", id), amount, Collections.unmodifiableList(targets), icon,
                c.getConfigurationSection("reward"));
    }
}
