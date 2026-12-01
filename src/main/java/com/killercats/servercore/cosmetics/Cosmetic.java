package com.killercats.servercore.cosmetics;

import org.bukkit.Effect;
import org.bukkit.Material;

/** One item from the cosmetics shop. */
public final class Cosmetic {

    public enum Category {
        TAG("tags", Material.NAME_TAG),
        COLOR("chat-colors", Material.INK_SACK),
        TRAIL("trails", Material.BLAZE_POWDER);

        public final String configKey;
        public final Material icon;

        Category(String configKey, Material icon) {
            this.configKey = configKey;
            this.icon = icon;
        }
    }

    public final Category category;
    public final String key;
    /** Unique id, stored in the database: "tags:monke". */
    public final String id;
    public final String name;
    public final double price;
    /** TAG: the tag text, COLOR: the color code(s), TRAIL: unused. */
    public final String value;
    public final Effect effect;
    public final Material icon;
    public final short iconData;
    public final String permission;

    Cosmetic(Category category, String key, String name, double price, String value, Effect effect, Material icon, short iconData, String permission) {
        this.category = category;
        this.key = key;
        this.id = category.configKey + ":" + key;
        this.name = name;
        this.price = price;
        this.value = value;
        this.effect = effect;
        this.icon = icon;
        this.iconData = iconData;
        this.permission = permission;
    }
}
