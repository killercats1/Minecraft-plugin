package com.killercats.servercore.playtime;

import com.killercats.servercore.ServerCore;
import com.killercats.servercore.command.BaseCommand;
import com.killercats.servercore.command.CommandFail;
import com.killercats.servercore.util.Rewards;
import com.killercats.servercore.util.Text;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.List;

/** /playtime, /playtime <player>, /playtime top, /playtime milestones */
public final class PlaytimeCommand extends BaseCommand {

    private final PlaytimeManager playtime;

    public PlaytimeCommand(ServerCore plugin, PlaytimeManager playtime) {
        super(plugin);
        this.playtime = playtime;
    }

    @Override
    protected void execute(CommandSender sender, String label, String[] args) {
        requirePermission(sender, "servercore.playtime");
        if (!playtime.enabled()) {
            throw new CommandFail("playtime.disabled");
        }
        if (args.length == 0) {
            Player player = requirePlayer(sender);
            int minutes = playtime.minutes(player);
            msg(sender, "playtime.self", "time", PlaytimeManager.format(minutes));
            for (PlaytimeManager.Milestone m : playtime.milestones()) {
                if (m.minutes > minutes) {
                    msg(sender, "playtime.next", "milestone", Text.color(m.name), "time", PlaytimeManager.format(m.minutes - minutes));
                    break;
                }
            }
            return;
        }
        String sub = args[0].toLowerCase(java.util.Locale.ROOT);
        if (sub.equals("top")) {
            playtime.top(10).whenComplete((list, error) -> plugin.sync(() -> {
                if (error != null) {
                    msg(sender, "general.error");
                    return;
                }
                plugin.messages().sendRaw(sender, "playtime.top-header");
                if (list.isEmpty()) {
                    msg(sender, "general.nothing-here");
                }
                int rank = 1;
                for (String[] row : list) {
                    plugin.messages().sendRaw(sender, "playtime.top-line", "rank", rank++, "player", row[0],
                            "time", PlaytimeManager.format(Integer.parseInt(row[1])));
                }
            }));
            return;
        }
        if (sub.equals("milestones") || sub.equals("rewards")) {
            plugin.messages().sendRaw(sender, "playtime.milestones-header");
            int mine = sender instanceof Player ? playtime.minutes((Player) sender) : -1;
            for (PlaytimeManager.Milestone m : playtime.milestones()) {
                String reward = Rewards.describe(plugin, m.reward);
                plugin.messages().sendRaw(sender, mine >= m.minutes ? "playtime.milestones-line-done" : "playtime.milestones-line",
                        "milestone", Text.color(m.name), "time", PlaytimeManager.format(m.minutes), "reward", reward.isEmpty() ? "-" : reward);
            }
            return;
        }
        requirePermission(sender, "servercore.playtime.others");
        String name = args[0];
        Player online = Bukkit.getPlayer(name);
        if (online != null) {
            msg(sender, "playtime.other", "player", online.getName(), "time", PlaytimeManager.format(playtime.minutes(online)));
            return;
        }
        plugin.players().lookupUuid(name).thenCompose(uuid -> {
            if (uuid == null) {
                return java.util.concurrent.CompletableFuture.completedFuture((Integer) null);
            }
            return playtime.minutes(uuid);
        }).whenComplete((minutes, error) -> plugin.sync(() -> {
            if (error != null) {
                msg(sender, "general.error");
            } else if (minutes == null) {
                msg(sender, "general.player-not-found", "player", name);
            } else {
                msg(sender, "playtime.other", "player", name, "time", PlaytimeManager.format(minutes));
            }
        }));
    }

    @Override
    protected List<String> complete(CommandSender sender, String[] args) {
        if (args.length == 1) {
            List<String> options = new java.util.ArrayList<String>(list("top", "milestones"));
            if (sender.hasPermission("servercore.playtime.others")) {
                for (Player p : Bukkit.getOnlinePlayers()) {
                    options.add(p.getName());
                }
            }
            return options;
        }
        return super.complete(sender, args);
    }
}
