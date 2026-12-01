package com.killercats.servercore.reports;

import com.killercats.servercore.ServerCore;
import com.killercats.servercore.util.DiscordWebhook;
import com.killercats.servercore.util.Sounds;
import com.killercats.servercore.util.Text;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Player reports (/report) and the staff queue (/reports). Reports are stored in sc_reports,
 * staff online are told straight away, and a Discord webhook can get a copy.
 */
public final class ReportManager implements Listener {

    public static final class Report {
        public final long id;
        public final String reporterName;
        public final String targetName;
        public final String reason;
        public final String world;
        public final double x;
        public final double y;
        public final double z;
        public final long created;

        Report(long id, String reporterName, String targetName, String reason, String world, double x, double y, double z, long created) {
            this.id = id;
            this.reporterName = reporterName;
            this.targetName = targetName;
            this.reason = reason;
            this.world = world;
            this.x = x;
            this.y = y;
            this.z = z;
            this.created = created;
        }

        public boolean isBug() {
            return targetName == null || targetName.isEmpty();
        }

        public Location location() {
            org.bukkit.World w = world == null ? null : Bukkit.getWorld(world);
            return w == null ? null : new Location(w, x, y, z);
        }
    }

    private final ServerCore plugin;
    private final Map<UUID, Long> lastReport = new HashMap<UUID, Long>();

    public ReportManager(ServerCore plugin) {
        this.plugin = plugin;
    }

    ConfigurationSection config() {
        ConfigurationSection section = plugin.getConfig().getConfigurationSection("reports");
        return section != null ? section : plugin.getConfig().createSection("reports");
    }

    public boolean enabled() {
        return config().getBoolean("enabled", true);
    }

    /** Seconds the player still has to wait, or 0. */
    long cooldownLeft(Player player) {
        if (player.hasPermission("servercore.reports.bypasscooldown")) {
            return 0;
        }
        Long last = lastReport.get(player.getUniqueId());
        long cooldown = config().getLong("cooldown-seconds", 60) * 1000L;
        if (last == null) {
            return 0;
        }
        long left = last + cooldown - System.currentTimeMillis();
        return left > 0 ? left : 0;
    }

    CompletableFuture<Integer> openCountBy(UUID reporter) {
        return plugin.database().query("SELECT COUNT(*) AS c FROM sc_reports WHERE reporter = ? AND status = 'OPEN'",
                rs -> rs.next() ? rs.getInt("c") : 0, reporter.toString());
    }

    /** Stores a report and alerts staff. Main thread. */
    void create(Player reporter, UUID targetUuid, String targetName, String reason) {
        lastReport.put(reporter.getUniqueId(), System.currentTimeMillis());
        Location loc = reporter.getLocation();
        long now = System.currentTimeMillis();
        String world = loc.getWorld().getName();
        plugin.database().update("INSERT INTO sc_reports (reporter, reporter_name, target, target_name, reason, world, x, y, z, created, status)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'OPEN')",
                reporter.getUniqueId().toString(), reporter.getName(), targetUuid == null ? null : targetUuid.toString(),
                targetName, reason, world, loc.getX(), loc.getY(), loc.getZ(), now);
        // Same database thread, so this sees the row just inserted.
        plugin.database().query("SELECT MAX(id) AS id FROM sc_reports WHERE reporter = ? AND created = ?",
                rs -> rs.next() ? rs.getLong("id") : 0L, reporter.getUniqueId().toString(), now)
                .whenComplete((id, error) -> plugin.sync(() -> {
                    long reportId = id == null ? 0 : id;
                    plugin.messages().send(reporter, "reports.sent", "id", reportId);
                    String key = targetName == null ? "reports.staff-alert-bug" : "reports.staff-alert";
                    int notified = 0;
                    for (Player staff : Bukkit.getOnlinePlayers()) {
                        if (staff.hasPermission("servercore.reports.notify")) {
                            plugin.messages().send(staff, key, "id", reportId, "reporter", reporter.getName(),
                                    "target", targetName == null ? "" : targetName, "reason", reason);
                            Sounds.play(staff, plugin.getConfig().getString("sounds.notify", "NOTE_PLING"));
                            notified++;
                        }
                    }
                    discord(plugin.messages().get(targetName == null ? "reports.discord-bug" : "reports.discord",
                            "id", reportId, "reporter", reporter.getName(), "target", targetName == null ? "" : targetName,
                            "reason", reason, "world", world, "online", notified));
                }));
    }

    CompletableFuture<List<Report>> open(int limit) {
        return plugin.database().query("SELECT id, reporter_name, target_name, reason, world, x, y, z, created FROM sc_reports"
                + " WHERE status = 'OPEN' ORDER BY id ASC LIMIT " + limit, rs -> {
            List<Report> list = new ArrayList<Report>();
            while (rs.next()) {
                list.add(new Report(rs.getLong("id"), rs.getString("reporter_name"), rs.getString("target_name"), rs.getString("reason"),
                        rs.getString("world"), rs.getDouble("x"), rs.getDouble("y"), rs.getDouble("z"), rs.getLong("created")));
            }
            return list;
        });
    }

    CompletableFuture<Integer> openCount() {
        return plugin.database().query("SELECT COUNT(*) AS c FROM sc_reports WHERE status = 'OPEN'", rs -> rs.next() ? rs.getInt("c") : 0);
    }

    /** Closes a report; completes with the reporter's UUID, or null when it wasn't open. */
    CompletableFuture<String> close(long id, String staffName, String note) {
        plugin.database().update("UPDATE sc_reports SET status = 'CLOSED', handled_by = ?, handled_at = ?, note = ? WHERE id = ? AND status = 'OPEN'",
                staffName, System.currentTimeMillis(), Text.trim(note, 255), id);
        return plugin.database().query("SELECT reporter FROM sc_reports WHERE id = ? AND handled_by = ? AND status = 'CLOSED'",
                rs -> rs.next() ? rs.getString("reporter") : null, id, staffName);
    }

    /** Tells the reporter, if online, that staff handled their report. */
    void notifyReporter(String reporterUuid, long id, String staffName, String note) {
        if (reporterUuid == null) {
            return;
        }
        try {
            Player reporter = Bukkit.getPlayer(UUID.fromString(reporterUuid));
            if (reporter != null) {
                plugin.messages().send(reporter, note.isEmpty() ? "reports.handled" : "reports.handled-note", "id", id, "staff", staffName, "note", note);
            }
        } catch (IllegalArgumentException ignored) {
            // not a UUID
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        if (!enabled() || !player.hasPermission("servercore.reports.notify")) {
            return;
        }
        openCount().thenAccept(count -> {
            if (count != null && count > 0) {
                Bukkit.getScheduler().runTaskLater(plugin, () -> {
                    if (player.isOnline()) {
                        plugin.messages().send(player, "reports.join-reminder", "count", count);
                    }
                }, 40L);
            }
        });
    }

    private void discord(String text) {
        String url = config().getString("discord-webhook-url", "");
        if (url == null || url.trim().isEmpty() || !plugin.isEnabled()) {
            return;
        }
        String webhook = url.trim();
        if (!DiscordWebhook.isValidUrl(webhook)) {
            plugin.getLogger().warning("reports.discord-webhook-url is not a Discord webhook URL.");
            return;
        }
        String clean = Text.strip(text);
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            try {
                DiscordWebhook.send(webhook, clean);
            } catch (Exception e) {
                plugin.getLogger().warning("Could not send the report to Discord: " + e.getMessage());
            }
        });
    }
}
