package com.killercats.servercore.quests;

import com.killercats.servercore.ServerCore;
import com.killercats.servercore.command.BaseCommand;
import com.killercats.servercore.command.CommandFail;
import com.killercats.servercore.util.Text;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.List;

/** /quests opens the menu; /quests list prints them in chat. */
public final class QuestCommand extends BaseCommand {

    private final QuestManager quests;

    public QuestCommand(ServerCore plugin, QuestManager quests) {
        super(plugin);
        this.quests = quests;
    }

    @Override
    protected void execute(CommandSender sender, String label, String[] args) {
        requirePermission(sender, "servercore.quests");
        Player player = requirePlayer(sender);
        if (!quests.enabled()) {
            throw new CommandFail("quests.disabled");
        }
        if (args.length > 0 && args[0].equalsIgnoreCase("list")) {
            QuestManager.PlayerQuests pq = quests.get(player);
            plugin.messages().sendRaw(sender, "quests.list-header");
            line(sender, pq, pq.daily, "quests.daily-header");
            line(sender, pq, pq.weekly, "quests.weekly-header");
            return;
        }
        new QuestMenu(quests, player).open(player);
    }

    private void line(CommandSender sender, QuestManager.PlayerQuests pq, List<Quest> list, String header) {
        sender.sendMessage(plugin.messages().get(header));
        for (Quest quest : list) {
            QuestManager.Progress p = pq.progress.get(pq.keyOf(quest));
            boolean done = p != null && p.done;
            plugin.messages().sendRaw(sender, done ? "quests.list-line-done" : "quests.list-line",
                    "quest", Text.color(quest.name), "progress", p == null ? 0 : p.value, "amount", quest.amount);
        }
    }

    @Override
    protected List<String> complete(CommandSender sender, String[] args) {
        return args.length == 1 ? list("list") : super.complete(sender, args);
    }
}
