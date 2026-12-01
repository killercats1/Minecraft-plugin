package com.killercats.servercore.cosmetics;

import com.killercats.servercore.ServerCore;
import com.killercats.servercore.command.BaseCommand;
import com.killercats.servercore.command.CommandFail;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/** /cosmetics opens the shop. */
public final class CosmeticsCommand extends BaseCommand {

    private final CosmeticsManager cosmetics;

    public CosmeticsCommand(ServerCore plugin, CosmeticsManager cosmetics) {
        super(plugin);
        this.cosmetics = cosmetics;
    }

    @Override
    protected void execute(CommandSender sender, String label, String[] args) {
        requirePermission(sender, "servercore.cosmetics");
        Player player = requirePlayer(sender);
        if (!cosmetics.enabled()) {
            throw new CommandFail("cosmetics.disabled");
        }
        new CosmeticsMenu(plugin, cosmetics, player).open(player);
    }
}
