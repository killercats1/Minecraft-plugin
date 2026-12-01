package com.killercats.servercore.quests;

import com.killercats.servercore.ServerCore;
import com.killercats.servercore.gui.Menu;
import com.killercats.servercore.util.ItemBuilder;
import com.killercats.servercore.util.Text;
import com.killercats.servercore.util.TimeUtil;
import org.bukkit.Material;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;

/** /quests: today's and this week's quests with progress bars. */
public final class QuestMenu extends Menu {

    public QuestMenu(QuestManager quests, Player player) {
        super(quests.plugin().messages().get("quests.menu-title"), 4);
        ServerCore plugin = quests.plugin();
        QuestManager.PlayerQuests pq = quests.get(player);
        for (int i = 0; i < inventory.getSize(); i++) {
            set(i, ItemBuilder.filler(), null);
        }
        set(4, new ItemBuilder(Material.WATCH).name(plugin.messages().get("quests.daily-header"))
                .lore(plugin.messages().getList("quests.header-lore", "time", TimeUtil.formatDuration(quests.millisUntilDailyReset()))).build(), null);
        row(quests, pq, pq.daily, 9);
        set(22, new ItemBuilder(Material.BOOK).name(plugin.messages().get("quests.weekly-header"))
                .lore(plugin.messages().getList("quests.header-lore", "time", TimeUtil.formatDuration(quests.millisUntilWeeklyReset()))).build(), null);
        row(quests, pq, pq.weekly, 27);
    }

    private void row(QuestManager quests, QuestManager.PlayerQuests pq, List<Quest> list, int rowStart) {
        ServerCore plugin = quests.plugin();
        if (list.isEmpty()) {
            set(rowStart + 4, new ItemBuilder(Material.BARRIER).name(plugin.messages().get("quests.none")).build(), null);
            return;
        }
        int n = Math.min(9, list.size());
        // Spread the quests out, centred in the row.
        int step = n <= 4 ? 2 : 1;
        int width = (n - 1) * step + 1;
        int slot = rowStart + (9 - width) / 2;
        for (int i = 0; i < n; i++, slot += step) {
            Quest quest = list.get(i);
            QuestManager.Progress p = pq.progress.get(pq.keyOf(quest));
            int value = p == null ? 0 : p.value;
            boolean done = p != null && p.done;
            String reward = quests.describeReward(quest.reward);
            List<String> lore = new ArrayList<String>(plugin.messages().getList(done ? "quests.item-lore-done" : "quests.item-lore",
                    "progress", value, "amount", quest.amount,
                    "bar", Text.progressBar((double) value / quest.amount, 20, "&a", "&7"),
                    "reward", reward.isEmpty() ? "-" : reward));
            ItemBuilder item = new ItemBuilder(done ? Material.EMERALD : quest.icon)
                    .name((done ? "&a&m" : "&e") + Text.strip(Text.color(quest.name))).lore(lore).hideFlags();
            set(slot, item.build(), null);
        }
    }
}
