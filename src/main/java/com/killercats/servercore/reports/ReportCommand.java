package com.killercats.servercore.reports;

import com.killercats.servercore.ServerCore;
import com.killercats.servercore.command.BaseCommand;
import com.killercats.servercore.command.CommandFail;
import com.killercats.servercore.util.Text;
import com.killercats.servercore.util.TimeUtil;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** /report <player|bug> <reason> */
public final class ReportCommand extends BaseCommand {

    private final ReportManager reports;

    public ReportCommand(ServerCore plugin, ReportManager reports) {
        super(plugin);
        this.reports = reports;
    }

    @Override
    protected void execute(CommandSender sender, String label, String[] args) {
        requirePermission(sender, "servercore.report");
        Player player = requirePlayer(sender);
        if (!reports.enabled()) {
            throw new CommandFail("reports.disabled");
        }
        if (args.length < 2) {
            usage("/" + label + " <player|bug> <reason>");
        }
        String reason = Text.strip(Text.join(args, 1)).trim();
        int min = reports.config().getInt("min-reason-length", 3);
        if (reason.length() < min) {
            throw new CommandFail("reports.reason-too-short", "min", min);
        }
        reason = Text.trim(reason, 200);
        long wait = reports.cooldownLeft(player);
        if (wait > 0) {
            throw new CommandFail("general.cooldown", "time", TimeUtil.formatDuration(wait));
        }
        boolean bug = args[0].equalsIgnoreCase("bug");
        String targetName = null;
        UUID targetUuid = null;
        if (!bug) {
            Player target = Bukkit.getPlayer(args[0]);
            if (target == null) {
                // Offline players can be reported too, as long as they have played here.
                targetName = args[0];
            } else {
                if (target == player) {
                    throw new CommandFail("reports.self");
                }
                targetName = target.getName();
                targetUuid = target.getUniqueId();
            }
        }
        final String finalReason = reason;
        final String finalName = targetName;
        final UUID finalUuid = targetUuid;
        int maxOpen = reports.config().getInt("max-open-per-player", 3);
        reports.openCountBy(player.getUniqueId()).thenCombine(
                finalName == null || finalUuid != null
                        ? java.util.concurrent.CompletableFuture.completedFuture(finalUuid)
                        : plugin.players().lookupUuid(finalName),
                (open, uuid) -> new Object[]{open, uuid}).whenComplete((result, error) -> plugin.sync(() -> {
            if (!player.isOnline()) {
                return;
            }
            if (error != null) {
                msg(player, "general.error");
                return;
            }
            int open = (Integer) result[0];
            UUID uuid = (UUID) result[1];
            if (maxOpen > 0 && open >= maxOpen && !player.hasPermission("servercore.reports.bypasscooldown")) {
                msg(player, "reports.too-many", "max", maxOpen);
                return;
            }
            if (finalName != null && uuid == null) {
                msg(player, "general.player-not-found", "player", finalName);
                return;
            }
            if (uuid != null && uuid.equals(player.getUniqueId())) {
                msg(player, "reports.self");
                return;
            }
            reports.create(player, uuid, finalName, finalReason);
        }));
    }

    @Override
    protected List<String> complete(CommandSender sender, String[] args) {
        if (args.length == 1) {
            List<String> options = new ArrayList<String>();
            options.add("bug");
            for (Player p : Bukkit.getOnlinePlayers()) {
                options.add(p.getName());
            }
            return options;
        }
        return list();
    }
}
