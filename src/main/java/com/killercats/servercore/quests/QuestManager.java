package com.killercats.servercore.quests;

import com.killercats.servercore.ServerCore;
import com.killercats.servercore.economy.TransactionType;
import com.killercats.servercore.util.Rewards;
import com.killercats.servercore.util.Sounds;
import com.killercats.servercore.util.Text;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.block.Block;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Monster;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.event.player.PlayerFishEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Daily and weekly quests. Every player gets a few quests per period, picked from the pool with a
 * random seed made from their UUID and the day/week, so nothing about the assignment needs storing.
 * Progress lives in sc_quests and the reward is paid as soon as a quest is finished.
 */
public final class QuestManager implements Listener {

    static final String BONUS = "_all_daily";

    /** Progress of one quest in one period. */
    static final class Progress {
        int value;
        boolean done;
        boolean dirty;
    }

    /** Online player's quests for the current day and week. */
    final class PlayerQuests {
        final UUID uuid;
        String dayKey = "";
        String weekKey = "";
        List<Quest> daily = Collections.emptyList();
        List<Quest> weekly = Collections.emptyList();
        final Map<String, Progress> progress = new HashMap<String, Progress>();
        boolean loaded;

        PlayerQuests(UUID uuid) {
            this.uuid = uuid;
        }

        /** Re-picks the quests when the day or week has rolled over. */
        void refresh() {
            String day = dayKey();
            String week = weekKey();
            if (!day.equals(dayKey)) {
                dayKey = day;
                daily = pick(uuid, Quest.Period.DAILY, day, config().getInt("daily-count", 3));
            }
            if (!week.equals(weekKey)) {
                weekKey = week;
                weekly = pick(uuid, Quest.Period.WEEKLY, week, config().getInt("weekly-count", 2));
            }
        }

        String keyOf(Quest quest) {
            return (quest.period == Quest.Period.DAILY ? dayKey : weekKey) + "|" + quest.id;
        }

        Progress get(String key) {
            Progress p = progress.get(key);
            if (p == null) {
                p = new Progress();
                progress.put(key, p);
            }
            return p;
        }
    }

    private static final int MAX_TRACKED_PLACED = 20000;

    private final ServerCore plugin;
    private final Map<String, Quest> pool = new LinkedHashMap<String, Quest>();
    private final Map<UUID, PlayerQuests> players = new ConcurrentHashMap<UUID, PlayerQuests>();
    private final String upsertSql;
    /** Blocks placed by players recently; breaking them again doesn't count for BREAK quests. */
    private final Map<String, Boolean> placed = new LinkedHashMap<String, Boolean>(1024, 0.75f, false) {
        private static final long serialVersionUID = 1L;

        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
            return size() > MAX_TRACKED_PLACED;
        }
    };
    /** killer|victim -> time of the last counted player kill, so two friends can't trade kills. */
    private final Map<String, Long> playerKills = new HashMap<String, Long>();

    public QuestManager(ServerCore plugin) {
        this.plugin = plugin;
        this.upsertSql = plugin.database().upsert("sc_quests", "uuid", "period", "quest", "progress", "done");
        reload();
        for (Player online : Bukkit.getOnlinePlayers()) {
            load(online);
        }
    }

    ConfigurationSection config() {
        ConfigurationSection section = plugin.getConfig().getConfigurationSection("quests");
        return section != null ? section : plugin.getConfig().createSection("quests");
    }

    public boolean enabled() {
        return config().getBoolean("enabled", true);
    }

    public void reload() {
        pool.clear();
        ConfigurationSection section = config().getConfigurationSection("pool");
        if (section != null) {
            for (String id : section.getKeys(false)) {
                ConfigurationSection c = section.getConfigurationSection(id);
                if (c == null) {
                    continue;
                }
                Quest quest = Quest.parse(id, c, plugin.getLogger());
                if (quest != null) {
                    pool.put(id, quest);
                }
            }
        }
        // Force everyone's quests to be picked again from the new pool.
        for (PlayerQuests pq : players.values()) {
            pq.dayKey = "";
            pq.weekKey = "";
            pq.refresh();
        }
    }

    // ------------------------------------------------------------------ periods

    private ZoneId zone() {
        String id = config().getString("timezone", "");
        if (id != null && !id.isEmpty()) {
            try {
                return ZoneId.of(id);
            } catch (Exception e) {
                // fall through to the server's zone
            }
        }
        return ZoneId.systemDefault();
    }

    String dayKey() {
        return "d" + LocalDate.now(zone()).toEpochDay();
    }

    String weekKey() {
        // 1970-01-01 was a Thursday, so +3 makes weeks start on Monday.
        return "w" + Math.floorDiv(LocalDate.now(zone()).toEpochDay() + 3, 7);
    }

    long millisUntilDailyReset() {
        ZonedDateTime now = ZonedDateTime.now(zone());
        return java.time.Duration.between(now, now.toLocalDate().plusDays(1).atStartOfDay(zone())).toMillis();
    }

    long millisUntilWeeklyReset() {
        ZonedDateTime now = ZonedDateTime.now(zone());
        LocalDate monday = now.toLocalDate().with(TemporalAdjusters.next(DayOfWeek.MONDAY));
        return java.time.Duration.between(now, monday.atStartOfDay(zone())).toMillis();
    }

    private List<Quest> pick(UUID uuid, Quest.Period period, String periodKey, int count) {
        List<Quest> candidates = new ArrayList<Quest>();
        for (Quest quest : pool.values()) {
            if (quest.period == period) {
                candidates.add(quest);
            }
        }
        long seed = uuid.getMostSignificantBits() ^ uuid.getLeastSignificantBits() ^ (periodKey.hashCode() * 0x9E3779B97F4A7C15L);
        Collections.shuffle(candidates, new Random(seed));
        return candidates.subList(0, Math.max(0, Math.min(count, candidates.size())));
    }

    // ------------------------------------------------------------------ loading / saving

    private void load(Player player) {
        PlayerQuests pq = new PlayerQuests(player.getUniqueId());
        pq.refresh();
        players.put(player.getUniqueId(), pq);
        String day = pq.dayKey;
        String week = pq.weekKey;
        plugin.database().query("SELECT period, quest, progress, done FROM sc_quests WHERE uuid = ? AND (period = ? OR period = ?)", rs -> {
            Map<String, Progress> map = new HashMap<String, Progress>();
            while (rs.next()) {
                Progress p = new Progress();
                p.value = rs.getInt("progress");
                p.done = rs.getInt("done") == 1;
                map.put(rs.getString("period") + "|" + rs.getString("quest"), p);
            }
            return map;
        }, player.getUniqueId().toString(), day, week).thenAccept(stored -> plugin.sync(() -> {
            if (players.get(player.getUniqueId()) != pq) {
                return;
            }
            for (Map.Entry<String, Progress> e : stored.entrySet()) {
                Progress live = pq.progress.get(e.getKey());
                if (live == null) {
                    pq.progress.put(e.getKey(), e.getValue());
                } else {
                    // Progress made while loading is added on top.
                    live.value += e.getValue().value;
                    live.done |= e.getValue().done;
                    live.dirty = true;
                }
            }
            pq.loaded = true;
        }));
    }

    private void save(PlayerQuests pq) {
        if (!pq.loaded) {
            return;
        }
        String day = pq.dayKey;
        String week = pq.weekKey;
        java.util.Iterator<Map.Entry<String, Progress>> it = pq.progress.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, Progress> e = it.next();
            String key = e.getKey();
            int bar = key.indexOf('|');
            String period = key.substring(0, bar);
            Progress p = e.getValue();
            if (p.dirty) {
                p.dirty = false;
                plugin.database().update(upsertSql, pq.uuid.toString(), period, key.substring(bar + 1), p.value, p.done ? 1 : 0);
            }
            if (!period.equals(day) && !period.equals(week)) {
                it.remove();
            }
        }
    }

    public void saveDirty() {
        for (PlayerQuests pq : players.values()) {
            save(pq);
        }
    }

    public void shutdown() {
        saveDirty();
    }

    /** Deletes progress older than two weeks so the table stays small. */
    public void purgeOld() {
        long today = LocalDate.now(zone()).toEpochDay();
        long week = Math.floorDiv(today + 3, 7);
        List<String> keep = new ArrayList<String>();
        for (int i = 0; i < 14; i++) {
            keep.add("d" + (today - i));
        }
        keep.add("w" + week);
        keep.add("w" + (week - 1));
        StringBuilder marks = new StringBuilder();
        for (int i = 0; i < keep.size(); i++) {
            marks.append(i == 0 ? "?" : ",?");
        }
        plugin.database().update("DELETE FROM sc_quests WHERE period NOT IN (" + marks + ")", keep.toArray());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        load(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        PlayerQuests pq = players.remove(event.getPlayer().getUniqueId());
        if (pq != null) {
            save(pq);
        }
        String prefix = event.getPlayer().getUniqueId() + "|";
        playerKills.keySet().removeIf(k -> k.startsWith(prefix));
    }

    PlayerQuests get(Player player) {
        PlayerQuests pq = players.get(player.getUniqueId());
        if (pq == null) {
            load(player);
            pq = players.get(player.getUniqueId());
        }
        pq.refresh();
        return pq;
    }

    // ------------------------------------------------------------------ progress

    private void progress(Player player, Quest.Type type, String target, int amount) {
        if (amount <= 0 || !enabled() || player.getGameMode() == GameMode.CREATIVE) {
            return;
        }
        PlayerQuests pq = players.get(player.getUniqueId());
        if (pq == null || !pq.loaded) {
            return;
        }
        pq.refresh();
        add(player, pq, pq.daily, type, target, amount);
        add(player, pq, pq.weekly, type, target, amount);
    }

    private void add(Player player, PlayerQuests pq, List<Quest> quests, Quest.Type type, String target, int amount) {
        for (Quest quest : quests) {
            if (quest.type != type || !quest.matches(target)) {
                continue;
            }
            Progress p = pq.get(pq.keyOf(quest));
            if (p.done) {
                continue;
            }
            p.value = Math.min(quest.amount, p.value + amount);
            p.dirty = true;
            if (p.value >= quest.amount) {
                complete(player, pq, quest, p);
            }
        }
    }

    private void complete(Player player, PlayerQuests pq, Quest quest, Progress p) {
        p.done = true;
        p.dirty = true;
        save(pq);
        String reward = Rewards.give(plugin, player, quest.reward, TransactionType.QUEST, "Quest " + quest.id);
        plugin.messages().send(player, reward.isEmpty() ? "quests.completed-no-reward" : "quests.completed",
                "quest", Text.color(quest.name), "reward", reward);
        Sounds.play(player, plugin.getConfig().getString("sounds.success", "LEVEL_UP"));

        if (quest.period == Quest.Period.DAILY && !pq.daily.isEmpty()) {
            for (Quest daily : pq.daily) {
                if (!pq.get(pq.keyOf(daily)).done) {
                    return;
                }
            }
            Progress bonus = pq.get(pq.dayKey + "|" + BONUS);
            ConfigurationSection bonusReward = config().getConfigurationSection("all-daily-bonus");
            if (bonus.done || bonusReward == null) {
                return;
            }
            bonus.done = true;
            bonus.value = 1;
            bonus.dirty = true;
            save(pq);
            String given = Rewards.give(plugin, player, bonusReward, TransactionType.QUEST, "All daily quests done");
            plugin.messages().send(player, "quests.all-daily", "reward", given);
        }
    }

    /** Called once a minute by the playtime counter. */
    public void onActiveMinute() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (!plugin.activity().isAfk(player)) {
                progress(player, Quest.Type.PLAYTIME, null, 1);
            }
        }
    }

    private static String key(Block block) {
        return block.getWorld().getName() + ',' + block.getX() + ',' + block.getY() + ',' + block.getZ();
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        placed.put(key(event.getBlockPlaced()), Boolean.TRUE);
        progress(event.getPlayer(), Quest.Type.PLACE, event.getBlockPlaced().getType().name(), 1);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    @SuppressWarnings("deprecation")
    public void onBreak(BlockBreakEvent event) {
        Block block = event.getBlock();
        boolean wasPlaced = placed.remove(key(block)) != null;
        switch (block.getType()) {
            case CROPS:
            case CARROT:
            case POTATO:
                // Crops are always planted by players, so count them only when fully grown instead.
                if (block.getData() < 7) {
                    return;
                }
                break;
            case NETHER_WARTS:
                if (block.getData() < 3) {
                    return;
                }
                break;
            default:
                if (wasPlaced) {
                    return;
                }
        }
        progress(event.getPlayer(), Quest.Type.BREAK, block.getType().name(), 1);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeath(EntityDeathEvent event) {
        Entity dead = event.getEntity();
        Player killer = event.getEntity().getKiller();
        if (killer == null || killer == dead) {
            return;
        }
        if (dead instanceof Player) {
            String pair = killer.getUniqueId() + "|" + dead.getUniqueId();
            long now = System.currentTimeMillis();
            Long last = playerKills.get(pair);
            long cooldown = config().getLong("player-kill-cooldown-minutes", 10) * 60000L;
            if (last != null && now - last < cooldown) {
                return;
            }
            playerKills.put(pair, now);
            progress(killer, Quest.Type.KILL, "PLAYER", 1);
            return;
        }
        progress(killer, Quest.Type.KILL, dead.getType().name(), 1);
        // "ANY_MOB" quests count every hostile mob.
        if (dead instanceof Monster) {
            progress(killer, Quest.Type.KILL, "ANY_MOB", 1);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onFish(PlayerFishEvent event) {
        if (event.getState() == PlayerFishEvent.State.CAUGHT_FISH) {
            progress(event.getPlayer(), Quest.Type.FISH, null, 1);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onCraft(CraftItemEvent event) {
        if (!(event.getWhoClicked() instanceof Player)) {
            return;
        }
        ItemStack result = event.getRecipe() == null ? null : event.getRecipe().getResult();
        if (result == null) {
            return;
        }
        int amount = result.getAmount();
        if (event.isShiftClick()) {
            // Shift-click crafts as many as the grid allows: the smallest stack in the matrix.
            int sets = Integer.MAX_VALUE;
            for (ItemStack ingredient : event.getInventory().getMatrix()) {
                if (ingredient != null && ingredient.getType() != org.bukkit.Material.AIR) {
                    sets = Math.min(sets, ingredient.getAmount());
                }
            }
            amount *= sets == Integer.MAX_VALUE ? 1 : sets;
        }
        progress((Player) event.getWhoClicked(), Quest.Type.CRAFT, result.getType().name(), amount);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        if (event.getTo() == null || event.getFrom().getBlockX() == event.getTo().getBlockX()
                && event.getFrom().getBlockZ() == event.getTo().getBlockZ()) {
            return;
        }
        Player player = event.getPlayer();
        if (player.isFlying() || player.isInsideVehicle()) {
            return;
        }
        progress(player, Quest.Type.WALK, null, 1);
    }

    String describeReward(ConfigurationSection reward) {
        return Rewards.describe(plugin, reward);
    }

    ServerCore plugin() {
        return plugin;
    }
}
