package com.killercats.servercore.cosmetics;

import com.killercats.servercore.ServerCore;
import com.killercats.servercore.economy.TransactionType;
import com.killercats.servercore.util.Money;
import com.killercats.servercore.util.Text;
import org.bukkit.Bukkit;
import org.bukkit.Effect;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitTask;

import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Cosmetics shop: chat tags, chat colors and particle trails bought with in-game money.
 * Every purchase is a money sink. Chat tags/colors are applied by {@link com.killercats.servercore.features.ChatFormatter}.
 */
public final class CosmeticsManager implements Listener {

    /** What an online player owns and has equipped. Read from the async chat thread, so fields are volatile. */
    static final class State {
        final Set<String> owned = ConcurrentHashMap.newKeySet();
        final Map<Cosmetic.Category, String> active = new ConcurrentHashMap<Cosmetic.Category, String>();
        volatile boolean loaded;
        Location lastTrail;
    }

    private final ServerCore plugin;
    private final Map<Cosmetic.Category, Map<String, Cosmetic>> catalog = new EnumMap<Cosmetic.Category, Map<String, Cosmetic>>(Cosmetic.Category.class);
    private final Map<UUID, State> states = new ConcurrentHashMap<UUID, State>();
    private final String activeUpsert;
    private BukkitTask trailTask;

    public CosmeticsManager(ServerCore plugin) {
        this.plugin = plugin;
        this.activeUpsert = plugin.database().upsert("sc_cosmetic_active", "uuid", "tag", "color", "trail");
        reload();
        for (Player online : Bukkit.getOnlinePlayers()) {
            load(online);
        }
    }

    private ConfigurationSection config() {
        ConfigurationSection section = plugin.getConfig().getConfigurationSection("cosmetics");
        return section != null ? section : plugin.getConfig().createSection("cosmetics");
    }

    public boolean enabled() {
        return config().getBoolean("enabled", true);
    }

    public void reload() {
        catalog.clear();
        for (Cosmetic.Category category : Cosmetic.Category.values()) {
            Map<String, Cosmetic> items = new LinkedHashMap<String, Cosmetic>();
            ConfigurationSection section = config().getConfigurationSection(category.configKey);
            if (section != null) {
                for (String key : section.getKeys(false)) {
                    ConfigurationSection c = section.getConfigurationSection(key);
                    Cosmetic cosmetic = c == null ? null : parse(category, key.toLowerCase(Locale.ROOT), c);
                    if (cosmetic != null) {
                        items.put(cosmetic.key, cosmetic);
                    }
                }
            }
            catalog.put(category, items);
        }
        if (trailTask != null) {
            trailTask.cancel();
        }
        long interval = Math.max(1, config().getLong("trail-interval-ticks", 3));
        trailTask = Bukkit.getScheduler().runTaskTimer(plugin, this::trails, interval, interval);
    }

    private Cosmetic parse(Cosmetic.Category category, String key, ConfigurationSection c) {
        String path = "cosmetics." + category.configKey + "." + key;
        String name = c.getString("name", key);
        double price = Math.max(0, c.getDouble("price", 0));
        String value = "";
        Effect effect = null;
        switch (category) {
            case TAG:
                value = c.getString("tag", name);
                break;
            case COLOR:
                value = c.getString("color", "");
                if (value == null || value.isEmpty()) {
                    plugin.getLogger().warning(path + " needs a 'color', for example '&b'.");
                    return null;
                }
                break;
            case TRAIL:
                try {
                    effect = Effect.valueOf(c.getString("effect", "").toUpperCase(Locale.ROOT));
                } catch (IllegalArgumentException e) {
                    effect = null;
                }
                if (effect == null || effect.getType() != Effect.Type.PARTICLE) {
                    plugin.getLogger().warning(path + ": '" + c.getString("effect") + "' is not a particle effect."
                            + " Try HEART, FLAME, HAPPY_VILLAGER, NOTE, WITCH_MAGIC, CLOUD, SNOWBALL_BREAK, PORTAL.");
                    return null;
                }
                break;
            default:
                break;
        }
        Material icon = category.icon;
        short data = category == Cosmetic.Category.COLOR ? (short) 12 : 0;
        String iconName = c.getString("icon", "");
        if (iconName != null && !iconName.isEmpty()) {
            Material parsed = Material.matchMaterial(iconName);
            if (parsed != null) {
                icon = parsed;
                data = (short) c.getInt("icon-data", 0);
            } else {
                plugin.getLogger().warning(path + ": unknown icon '" + iconName + "'.");
            }
        }
        String permission = c.getString("permission", "");
        return new Cosmetic(category, key, name, price, value, effect, icon, data, permission == null ? "" : permission);
    }

    public Map<String, Cosmetic> items(Cosmetic.Category category) {
        Map<String, Cosmetic> items = catalog.get(category);
        return items == null ? Collections.<String, Cosmetic>emptyMap() : items;
    }

    // ------------------------------------------------------------------ loading

    private void load(Player player) {
        State state = new State();
        states.put(player.getUniqueId(), state);
        String uuid = player.getUniqueId().toString();
        plugin.database().query("SELECT cosmetic FROM sc_cosmetics WHERE uuid = ?", rs -> {
            java.util.List<String> list = new java.util.ArrayList<String>();
            while (rs.next()) {
                list.add(rs.getString("cosmetic"));
            }
            return list;
        }, uuid).thenAccept(state.owned::addAll);
        plugin.database().query("SELECT tag, color, trail FROM sc_cosmetic_active WHERE uuid = ?", rs -> {
            Map<Cosmetic.Category, String> map = new EnumMap<Cosmetic.Category, String>(Cosmetic.Category.class);
            if (rs.next()) {
                put(map, Cosmetic.Category.TAG, rs.getString("tag"));
                put(map, Cosmetic.Category.COLOR, rs.getString("color"));
                put(map, Cosmetic.Category.TRAIL, rs.getString("trail"));
            }
            return map;
        }, uuid).thenAccept(map -> {
            // Both queries run in order on the database thread, so 'owned' is filled by now.
            state.active.putAll(map);
            state.loaded = true;
        });
    }

    private static void put(Map<Cosmetic.Category, String> map, Cosmetic.Category category, String value) {
        if (value != null && !value.isEmpty()) {
            map.put(category, value);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        load(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        states.remove(event.getPlayer().getUniqueId());
    }

    State state(Player player) {
        State state = states.get(player.getUniqueId());
        if (state == null) {
            load(player);
            state = states.get(player.getUniqueId());
        }
        return state;
    }

    private void saveActive(UUID uuid, State state) {
        plugin.database().update(activeUpsert, uuid.toString(),
                nullToEmpty(state.active.get(Cosmetic.Category.TAG)),
                nullToEmpty(state.active.get(Cosmetic.Category.COLOR)),
                nullToEmpty(state.active.get(Cosmetic.Category.TRAIL)));
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }

    // ------------------------------------------------------------------ actions (main thread)

    public boolean owns(Player player, Cosmetic cosmetic) {
        State state = state(player);
        if (cosmetic.price <= 0) {
            // Free cosmetics belong to everyone who has their permission (or to everyone without one).
            return cosmetic.permission.isEmpty() || player.hasPermission(cosmetic.permission);
        }
        return state.owned.contains(cosmetic.id) || player.hasPermission("servercore.cosmetics.all");
    }

    public boolean isActive(Player player, Cosmetic cosmetic) {
        return cosmetic.key.equals(state(player).active.get(cosmetic.category));
    }

    /** Buys a cosmetic. Returns the message key describing the result. */
    String buy(Player player, Cosmetic cosmetic) {
        State state = state(player);
        if (!state.loaded) {
            return "cosmetics.loading";
        }
        if (owns(player, cosmetic)) {
            return "cosmetics.already-owned";
        }
        if (!cosmetic.permission.isEmpty() && !player.hasPermission(cosmetic.permission)) {
            return "cosmetics.locked";
        }
        if (!plugin.economyReady()) {
            return "general.economy-unavailable";
        }
        if (!plugin.economy().has(player, cosmetic.price)) {
            return "cosmetics.cannot-afford";
        }
        if (!plugin.economy().withdraw(player, cosmetic.price)) {
            return "general.transaction-failed";
        }
        plugin.transactions().log(TransactionType.COSMETIC, player.getUniqueId(), null, -cosmetic.price,
                "Bought " + Text.trim(Text.strip(Text.color(cosmetic.name)), 150));
        state.owned.add(cosmetic.id);
        String insert = plugin.database().isMySql()
                ? "INSERT IGNORE INTO sc_cosmetics (uuid, cosmetic, bought) VALUES (?, ?, ?)"
                : "INSERT OR IGNORE INTO sc_cosmetics (uuid, cosmetic, bought) VALUES (?, ?, ?)";
        plugin.database().update(insert, player.getUniqueId().toString(), cosmetic.id, System.currentTimeMillis());
        state.active.put(cosmetic.category, cosmetic.key);
        saveActive(player.getUniqueId(), state);
        return "cosmetics.bought";
    }

    /** Equips the cosmetic, or takes it off when it is already equipped. Returns the message key. */
    String toggle(Player player, Cosmetic cosmetic) {
        State state = state(player);
        if (!owns(player, cosmetic)) {
            return "cosmetics.not-owned";
        }
        if (cosmetic.key.equals(state.active.get(cosmetic.category))) {
            state.active.remove(cosmetic.category);
            saveActive(player.getUniqueId(), state);
            return "cosmetics.unequipped";
        }
        state.active.put(cosmetic.category, cosmetic.key);
        saveActive(player.getUniqueId(), state);
        return "cosmetics.equipped";
    }

    void clear(Player player, Cosmetic.Category category) {
        State state = state(player);
        if (state.active.remove(category) != null) {
            saveActive(player.getUniqueId(), state);
        }
    }

    // ------------------------------------------------------------------ effects

    private Cosmetic active(Player player, Cosmetic.Category category) {
        State state = states.get(player.getUniqueId());
        if (state == null || !enabled()) {
            return null;
        }
        String key = state.active.get(category);
        Cosmetic cosmetic = key == null ? null : items(category).get(key);
        // Rank-only cosmetics stop working if the rank is lost.
        if (cosmetic != null && !cosmetic.permission.isEmpty() && cosmetic.price <= 0 && !player.hasPermission(cosmetic.permission)) {
            return null;
        }
        return cosmetic;
    }

    /** Chat tag followed by a space, or "" (safe to call from the async chat thread). */
    public String chatTag(Player player) {
        Cosmetic tag = active(player, Cosmetic.Category.TAG);
        return tag == null ? "" : Text.color(tag.value) + Text.color("&r") + " ";
    }

    /** Chat message color, or null when none is equipped (safe to call from the async chat thread). */
    public String chatColor(Player player) {
        Cosmetic color = active(player, Cosmetic.Category.COLOR);
        return color == null ? null : Text.color(color.value);
    }

    private void trails() {
        if (!enabled()) {
            return;
        }
        for (Player player : Bukkit.getOnlinePlayers()) {
            Cosmetic trail = active(player, Cosmetic.Category.TRAIL);
            if (trail == null) {
                continue;
            }
            State state = states.get(player.getUniqueId());
            Location now = player.getLocation();
            Location last = state.lastTrail;
            state.lastTrail = now;
            boolean moved = last != null && last.getWorld() == now.getWorld() && last.distanceSquared(now) > 0.01;
            if (!moved || player.getGameMode() == GameMode.SPECTATOR || player.hasPotionEffect(PotionEffectType.INVISIBILITY)
                    || player.hasMetadata("vanished")) {
                continue;
            }
            now.getWorld().spigot().playEffect(now.clone().add(0, 0.15, 0), trail.effect, 0, 0, 0.25f, 0.05f, 0.25f, 0.01f, 3, 32);
        }
    }

    public void shutdown() {
        if (trailTask != null) {
            trailTask.cancel();
        }
    }

    static String price(Cosmetic cosmetic) {
        return cosmetic.price <= 0 ? "Free" : Money.format(cosmetic.price);
    }
}
