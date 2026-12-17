package domenderchest.rescue;

import domenderchest.unlock.UnlockCalculator;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.UUID;

/** 救出 GUI の組み立て。 */
public final class RescueGui {

    /** 中身の画面はちょうど下 3 段ぶん（27 枠）。運営がそのまま取り出せる。 */
    public static final int CONTENT_SIZE = UnlockCalculator.EXTRA_SLOTS;

    private static final SimpleDateFormat STAMP = new SimpleDateFormat("MM/dd HH:mm:ss");

    private RescueGui() {
    }

    /** 候補が2件以上あるときの一覧。1件ずつが「いつ・何個・なぜ落ちたか」を持つ。 */
    public static Inventory openList(Player staff, UUID target, String targetName,
                                     List<RescueStore.Entry> entries) {
        int size = Math.max(9, Math.min(54, ((entries.size() + 8) / 9) * 9));
        RescueHolder holder = RescueHolder.list(target, targetName, entries);
        Inventory inv = Bukkit.createInventory(holder, size,
                Component.text(targetName + " の救出ファイル", NamedTextColor.DARK_RED));
        holder.attach(inv);
        // 同じ中身のファイルが複数あることが実際にある（実測で4件）。
        // 気づかず両方渡すと複製になるので、印を付ける
        java.util.Map<String, Integer> sameContent = new java.util.HashMap<>();
        for (RescueStore.Entry e : entries) {
            sameContent.merge(fingerprint(e), 1, Integer::sum);
        }
        for (int i = 0; i < entries.size() && i < size; i++) {
            RescueStore.Entry e = entries.get(i);
            List<String> lore = new ArrayList<>();
            lore.add("保存できなかった時刻: " + STAMP.format(new Date(e.savedAt())));
            lore.add("入っているもの: " + e.itemCount() + " 個");
            lore.add("理由: " + e.reason() + " / rev " + e.rev());
            if (sameContent.getOrDefault(fingerprint(e), 0) > 1) {
                lore.add("");
                lore.add("⚠ 同じ中身のファイルが他にもあります");
                lore.add("  両方渡すと複製になります");
            }
            lore.add("");
            lore.add("クリックで中身を開く");
            inv.setItem(i, button(e.hasItems() ? Material.CHEST : Material.GLASS_BOTTLE,
                    STAMP.format(new Date(e.savedAt())) + " の退避", lore));
        }
        staff.openInventory(inv);
        return inv;
    }

    /** 中身の画面。**ここは素の 27 枠**で、運営が自由に取り出せる。 */
    public static Inventory openContent(Player staff, UUID target, String targetName,
                                        RescueStore.Entry entry) {
        RescueHolder holder = RescueHolder.content(target, targetName, entry);
        Inventory inv = Bukkit.createInventory(holder, CONTENT_SIZE,
                Component.text(targetName + " の退避（" + STAMP.format(new Date(entry.savedAt())) + "）",
                        NamedTextColor.DARK_RED));
        holder.attach(inv);
        ItemStack[] items = entry.items();
        for (int i = 0; i < CONTENT_SIZE && i < items.length; i++) {
            inv.setItem(i, items[i] == null ? null : items[i].clone());
        }
        staff.openInventory(inv);
        return inv;
    }

    /** 中身が同じかどうかを見るための指紋。種類・個数・並びが同じなら同じ文字列になる。 */
    private static String fingerprint(RescueStore.Entry entry) {
        StringBuilder sb = new StringBuilder();
        for (ItemStack item : entry.items()) {
            if (item == null || item.getType().isAir()) {
                sb.append('-');
            } else {
                sb.append(item.getType().name()).append('x').append(item.getAmount());
                if (item.hasItemMeta()) {
                    sb.append('#').append(item.getItemMeta().hashCode());
                }
            }
            sb.append('|');
        }
        return sb.toString();
    }

    private static ItemStack button(Material material, String name, List<String> lore) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.displayName(Component.text(name, NamedTextColor.YELLOW)
                    .decoration(TextDecoration.ITALIC, false));
            List<Component> lines = new ArrayList<>();
            for (String line : lore) {
                lines.add(Component.text(line, NamedTextColor.GRAY)
                        .decoration(TextDecoration.ITALIC, false));
            }
            meta.lore(lines);
            item.setItemMeta(meta);
        }
        return item;
    }
}
