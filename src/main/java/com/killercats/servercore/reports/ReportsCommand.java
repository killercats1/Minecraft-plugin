package com.killercats.servercore.reports;

import com.killercats.servercore.ServerCore;
import com.killercats.servercore.command.BaseCommand;
import com.killercats.servercore.command.CommandFail;
import com.killercats.servercore.gui.Menu;
import com.killercats.servercore.util.ItemBuilder;
import com.killercats.servercore.util.Text;
import com.killercats.servercore.util.TimeUtil;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.List;
import java.util.Locale;

/** Staff queue: /reports (menu), /reports list, /reports close <id> [note], /reports tp <id>. */
public final class ReportsCommand extends BaseCommand {

    private final ReportManager reports;

    public ReportsCommand(ServerCore plugin, ReportManager reports) {
        super(plugin);
        this.reports = reports;
    }

    @Override
    protected void execute(CommandSender sender, String label, String[] args) {
        requirePermission(sender, "servercore.reports");
        String sub = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "": {
                if (!(sender instanceof Player)) {
                    list(sender);
                    return;
                }
                Player player = (Player) sender;
                reports.open(45).whenComplete((list, error) -> plugin.sync(() -> {
                    if (error != null) {
                        msg(sender, "general.error");
                    } else if (player.isOnline()) {
                        new QueueMenu(list).open(player);
                    }
                }));
                return;
            }
            case "list":
                list(sender);
                return;
            case "close": {
                if (args.length < 2) {
                    usage("/" + label + " close <id> [note]");
                }
                long id = requireInt(args[1], 1, Integer.MAX_VALUE);
                String note = args.length > 2 ? Text.strip(Text.join(args, 2)) : "";
                close(sender, id, note);
                return;
            }
            case "tp": {
                Player player = requirePlayer(sender);
                if (args.length < 2) {
                    usage("/" + label + " tp <id>");
                }
                long id = requireInt(args[1], 1, Integer.MAX_VALUE);
                reports.open(1000).whenComplete((list, error) -> plugin.sync(() -> {
                    if (error != null) {
                        msg(sender, "general.error");
                        return;
                    }
                    for (ReportManager.Report report : list) {
                        if (report.id == id) {
                            teleport(player, report);
                            return;
                        }
                    }
                    msg(sender, "reports.not-open", "id", id);
                }));
                return;
            }
            default:
                usage("/" + label + " [list|close <id> [note]|tp <id>]");
        }
    }

    private void list(CommandSender sender) {
        reports.open(20).whenComplete((list, error) -> plugin.sync(() -> {
            if (error != null) {
                msg(sender, "general.error");
                return;
            }
            plugin.messages().sendRaw(sender, "reports.list-header", "count", list.size());
            if (list.isEmpty()) {
                msg(sender, "reports.none-open");
            }
            for (ReportManager.Report r : list) {
                plugin.messages().sendRaw(sender, r.isBug() ? "reports.list-line-bug" : "reports.list-line", "id", r.id,
                        "reporter", r.reporterName, "target", r.isBug() ? "" : r.targetName, "reason", r.reason,
                        "age", TimeUtil.formatDuration(System.currentTimeMillis() - r.created));
            }
        }));
    }

    private void close(CommandSender sender, long id, String note) {
        String staff = sender.getName();
        reports.close(id, staff, note).whenComplete((reporter, error) -> plugin.sync(() -> {
            if (error != null) {
                msg(sender, "general.error");
            } else if (reporter == null) {
                msg(sender, "reports.not-open", "id", id);
            } else {
                msg(sender, "reports.closed", "id", id);
                reports.notifyReporter(reporter, id, staff, note);
            }
        }));
    }

    private void teleport(Player player, ReportManager.Report report) {
        Location loc = report.location();
        if (loc == null) {
            msg(player, "reports.no-location", "id", report.id);
            return;
        }
        player.teleport(loc);
        msg(player, "reports.teleported", "id", report.id);
    }

    @Override
    protected List<String> complete(CommandSender sender, String[] args) {
        return args.length == 1 ? list("list", "close", "tp") : list();
    }

    /** Open reports as paper; left-click teleports to where it was made, right-click closes it. */
    private final class QueueMenu extends Menu {

        QueueMenu(List<ReportManager.Report> list) {
            super(plugin.messages().get("reports.menu-title", "count", list.size()), 6);
            int slot = 0;
            for (ReportManager.Report r : list) {
                if (slot >= 45) {
                    break;
                }
                List<String> lore = plugin.messages().getList(r.isBug() ? "reports.item-lore-bug" : "reports.item-lore",
                        "reporter", r.reporterName, "target", r.isBug() ? "" : r.targetName, "reason", r.reason,
                        "age", TimeUtil.formatDuration(System.currentTimeMillis() - r.created), "world", r.world == null ? "?" : r.world);
                String name = plugin.messages().get(r.isBug() ? "reports.item-name-bug" : "reports.item-name", "id", r.id,
                        "target", r.isBug() ? "" : r.targetName);
                set(slot++, new ItemBuilder(r.isBug() ? Material.REDSTONE : Material.PAPER).name(name).lore(lore).build(), (p, event) -> {
                    p.closeInventory();
                    if (event.isRightClick()) {
                        close(p, r.id, "");
                    } else if (event.isShiftClick() && !r.isBug() && Bukkit.getPlayerExact(r.targetName) != null) {
                        p.teleport(Bukkit.getPlayerExact(r.targetName));
                        msg(p, "reports.teleported-target", "player", r.targetName);
                    } else {
                        teleport(p, r);
                    }
                });
            }
            if (list.isEmpty()) {
                set(22, new ItemBuilder(Material.EMERALD).name(plugin.messages().get("reports.none-open")).build(), null);
            }
        }
    }
}
