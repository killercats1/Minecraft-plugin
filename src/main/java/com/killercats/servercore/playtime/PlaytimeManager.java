package com.killercats.servercore.playtime;

import com.killercats.servercore.ServerCore;
import com.killercats.servercore.economy.TransactionType;
import com.killercats.servercore.util.Rewards;
import com.killercats.servercore.util.Sounds;
import com.killercats.servercore.util.Text;
import org.bukkit.Bukkit;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Counts active (non-AFK) minutes per player and pays milestone rewards (10h, 50h, ...).
 * AFK time never counts, so idling in a corner can't farm milestones.
 */
public final class PlaytimeManager implements Listener {

    public static final class Entry {
        final UUID uuid;
        String name;
        int minutes;
        final Set<String> claimed = new LinkedHashSet<String>();
        boolean loaded;
        boolean dirty;

        Entry(UUID uuid, String name) {
            this.uuid = uuid;
            this.name = name;
        }
    }

    public static final class Milestone {
        public final String id;
        public final int minutes;
        public final String name;
        public final ConfigurationSection reward;
        public final boolean broadcast;

        Milestone(String id, int minutes, String name, ConfigurationSection reward, boolean broadcast) {
            this.id = id;
            this.minutes = minutes;
            this.name = name;
            this.reward = reward;
            this.broadcast = broadcast;
        }
    }

    private final ServerCore plugin;
    private final Map<UUID, Entry> cache = new ConcurrentHashMap<UUID, Entry>();
    private final String upsertSql;
    private final List<Milestone> milestones = new ArrayList<Milestone>();
    private BukkitTask task;

    public PlaytimeManager(ServerCore plugin) {
        this.plugin = plugin;
        this.upsertSql = plugin.database().upsert("sc_playtime", "uuid", "name", "minutes", "milestones");
        reload();
        task = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 20L * 60, 20L * 60);
        for (Player online : Bukkit.getOnlinePlayers()) {
            load(online);
        }
    }

    private ConfigurationSection config() {
        ConfigurationSection section = plugin.getConfig().getConfigurationSection("playtime");
        return section != null ? section : plugin.getConfig().createSection("playtime");
    }

    public boolean enabled() {
        return config().getBoolean("enabled", true);
    }

    public void reload() {
        milestones.clear();
        ConfigurationSection section = config().getConfigurationSection("milestones");
        if (section == null) {
            return;
        }
        for (String id : section.getKeys(false)) {
            ConfigurationSection m = section.getConfigurationSection(id);
            if (m == null) {
                continue;
            }
            int minutes = (int) Math.round(m.getDouble("hours", 0) * 60);
            if (minutes <= 0) {
                plugin.getLogger().warning("playtime.milestones." + id + " needs 'hours' above 0.");
                continue;
            }
            milestones.add(new Milestone(id, minutes, m.getString("name", id), m.getConfigurationSection("reward"), m.getBoolean("broadcast", true)));
        }
        milestones.sort((a, b) -> Integer.compare(a.minutes, b.minutes));
    }

    public List<Milestone> milestones() {
        return milestones;
    }

    // ------------------------------------------------------------------ loading / saving

    private void load(Player player) {
        Entry entry = new Entry(player.getUniqueId(), player.getName());
        cache.put(player.getUniqueId(), entry);
        query(player.getUniqueId()).thenAccept(stored -> plugin.sync(() -> {
            if (cache.get(player.getUniqueId()) != entry) {
                return;
            }
            if (stored != null) {
                // Minutes counted while the load was in flight are kept on top of the stored total.
                entry.minutes += stored.minutes;
                entry.claimed.addAll(stored.claimed);
            }
            entry.loaded = true;
            entry.dirty = true;
        }));
    }

    private CompletableFuture<Entry> query(UUID uuid) {
        return plugin.database().query("SELECT name, minutes, milestones FROM sc_playtime WHERE uuid = ?", rs -> {
            if (!rs.next()) {
                return null;
            }
            Entry e = new Entry(uuid, rs.getString("name"));
            e.minutes = rs.getInt("minutes");
            String claimed = rs.getString("milestones");
            if (claimed != null) {
                for (String id : claimed.split(",")) {
                    if (!id.trim().isEmpty()) {
                        e.claimed.add(id.trim());
                    }
                }
            }
            return e;
        }, uuid.toString());
    }

    private void save(Entry entry) {
        if (!entry.loaded) {
            return;
        }
        entry.dirty = false;
        StringBuilder claimed = new StringBuilder();
        for (String id : entry.claimed) {
            if (claimed.length() > 0) {
                claimed.append(',');
            }
            claimed.append(id);
        }
        plugin.database().update(upsertSql, entry.uuid.toString(), entry.name, entry.minutes, Text.trim(claimed.toString(), 1000));
    }

    public void saveDirty() {
        for (Entry entry : cache.values()) {
            if (entry.dirty) {
                save(entry);
            }
        }
    }

    public void shutdown() {
        if (task != null) {
            task.cancel();
        }
        for (Entry entry : cache.values()) {
            save(entry);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        load(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        Entry entry = cache.remove(event.getPlayer().getUniqueId());
        if (entry != null) {
            save(entry);
        }
    }

    // ------------------------------------------------------------------ counting

    private void tick() {
        if (!enabled()) {
            return;
        }
        for (Player player : Bukkit.getOnlinePlayers()) {
            Entry entry = cache.get(player.getUniqueId());
            if (entry == null || plugin.activity().isAfk(player)) {
                continue;
            }
            entry.minutes++;
            entry.dirty = true;
            if (entry.loaded) {
                checkMilestones(player, entry);
            }
        }
        if (plugin.quests() != null) {
            plugin.quests().onActiveMinute();
        }
    }

    private void checkMilestones(Player player, Entry entry) {
        for (Milestone milestone : milestones) {
            if (entry.minutes < milestone.minutes || entry.claimed.contains(milestone.id)) {
                continue;
            }
            entry.claimed.add(milestone.id);
            entry.dirty = true;
            save(entry);
            String reward = Rewards.give(plugin, player, milestone.reward, TransactionType.PLAYTIME, "Playtime milestone " + milestone.id);
            plugin.messages().send(player, reward.isEmpty() ? "playtime.milestone-no-reward" : "playtime.milestone",
                    "milestone", Text.color(milestone.name), "reward", reward);
            Sounds.play(player, plugin.getConfig().getString("sounds.success", "LEVEL_UP"));
            if (milestone.broadcast) {
                String line = plugin.messages().get("playtime.broadcast", "player", player.getName(), "milestone", Text.color(milestone.name));
                if (!line.isEmpty()) {
                    for (Player online : Bukkit.getOnlinePlayers()) {
                        if (online != player) {
                            online.sendMessage(plugin.messages().prefix() + line);
                        }
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------ lookups

    /** Active minutes of an online player (0 when unknown). */
    public int minutes(Player player) {
        Entry entry = cache.get(player.getUniqueId());
        return entry == null ? 0 : entry.minutes;
    }

    /** Active minutes of any player; online players come from the cache. */
    public CompletableFuture<Integer> minutes(UUID uuid) {
        Entry entry = cache.get(uuid);
        if (entry != null && entry.loaded) {
            return CompletableFuture.completedFuture(entry.minutes);
        }
        return query(uuid).thenApply(stored -> (stored == null ? 0 : stored.minutes) + (entry == null ? 0 : entry.minutes));
    }

    public CompletableFuture<List<String[]>> top(int limit) {
        saveDirty();
        return plugin.database().query("SELECT name, minutes FROM sc_playtime WHERE minutes > 0 ORDER BY minutes DESC LIMIT " + limit, rs -> {
            List<String[]> list = new ArrayList<String[]>();
            while (rs.next()) {
                list.add(new String[]{rs.getString("name"), String.valueOf(rs.getInt("minutes"))});
            }
            return list;
        });
    }

    public static String format(int minutes) {
        int hours = minutes / 60;
        int rest = minutes % 60;
        return hours > 0 ? hours + "h " + rest + "m" : rest + "m";
    }
}
