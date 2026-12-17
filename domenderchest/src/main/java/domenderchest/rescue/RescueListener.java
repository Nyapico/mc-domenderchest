package domenderchest.rescue;

import domenderchest.DomEnderChestPlugin;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

import java.nio.file.Files;

/**
 * 救出 GUI の操作。
 *
 * <p>判定は {@link RescueHolder} のみ。本体のエンダーチェスト GUI（{@code EcHolder}）とは
 * 別クラスなので、混ざることはない。
 *
 * <p>中身の画面は<b>わざと素の入れ物にしてある</b>。運営がそのまま取り出せるほうが早いし、
 * クリックを細かく禁止すると取り残しが起きる。代わりに<b>閉じたときに残りを必ず書き戻す</b>。
 */
public final class RescueListener implements Listener {

    private final DomEnderChestPlugin plugin;
    private final RescueStore store;

    public RescueListener(DomEnderChestPlugin plugin, RescueStore store) {
        this.plugin = plugin;
        this.store = store;
    }

    /** 一覧のクリックだけ拾う。中身の画面は素通しする。 */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onClick(InventoryClickEvent event) {
        Inventory top = event.getView().getTopInventory();
        InventoryHolder holder = top.getHolder(false);
        if (!(holder instanceof RescueHolder rescue)) {
            return;
        }
        if (rescue.screen() != RescueHolder.Screen.LIST) {
            return;   // 中身の画面は自由に触らせる
        }
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player staff)) {
            return;
        }
        if (event.getClickedInventory() != top) {
            return;
        }
        int slot = event.getSlot();
        if (slot < 0 || slot >= rescue.entries().size()) {
            return;
        }
        RescueStore.Entry listed = rescue.entries().get(slot);
        if (!store.lock(listed.path())) {
            staff.sendMessage(Component.text("そのファイルは他の人が開いています", NamedTextColor.RED));
            return;
        }
        // 一覧は /ec restore を叩いた時点のスナップショット。運営が 2 人いると、
        // 先に取り出した側の書き戻しが終わった後でも、こちらの一覧は古い中身を持ったままになる。
        // そのまま開くと書き戻し前の全量が出て複製になるので、開く直前に読み直す
        RescueStore.Entry entry = Files.isRegularFile(listed.path()) ? store.load(listed.path()) : null;
        if (entry == null) {
            store.unlock(listed.path());
            staff.sendMessage(Component.text("その退避はもう処理済みです（/ec restore で開き直してください）",
                    NamedTextColor.RED));
            return;
        }
        // 開き直すと一覧が閉じるので、閉じた側で unlock しないよう画面種別で見分けている
        RescueGui.openContent(staff, rescue.target(), rescue.targetName(), entry);
    }

    /**
     * 閉じたら残りを書き戻す。
     *
     * <p><b>ここが要。</b>取り出したぶんだけ減らして書き戻し、空になったら done/ へ移す。
     * 書き戻しをしないと、次に開いたときにまた同じ中身が出て複製になる。
     */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onClose(InventoryCloseEvent event) {
        InventoryHolder holder = event.getInventory().getHolder(false);
        if (!(holder instanceof RescueHolder rescue)
                || rescue.screen() != RescueHolder.Screen.CONTENT) {
            return;
        }
        RescueStore.Entry entry = rescue.entry();
        ItemStack[] remaining = new ItemStack[RescueGui.CONTENT_SIZE];
        for (int i = 0; i < RescueGui.CONTENT_SIZE; i++) {
            remaining[i] = event.getInventory().getItem(i);
        }
        RescueStore.WriteResult result;
        try {
            result = store.writeBack(entry, remaining);
        } catch (RuntimeException e) {
            // writeBack が予期せぬもので落ちても、開きっぱなしの印だけは必ず外す
            result = RescueStore.WriteResult.FAILED;
            plugin.getLogger().log(java.util.logging.Level.SEVERE,
                    "救出ファイルの書き戻しで例外: " + entry.path(), e);
        } finally {
            store.unlock(entry.path());
        }
        if (event.getPlayer() instanceof Player staff) {
            switch (result) {
                case DONE -> staff.sendMessage(
                        Component.text("全部渡し終えたので、この退避は done/ へ移しました", NamedTextColor.GREEN));
                case KEPT -> staff.sendMessage(
                        Component.text("残りを書き戻しました（まだ中身があります）", NamedTextColor.YELLOW));
                case FAILED -> {
                    // ファイルは取り出す前のまま。このまま配ると複製になる
                    staff.sendMessage(Component.text(
                            "書き戻せませんでした。中身を戻してから閉じ直してください", NamedTextColor.RED));
                    staff.sendMessage(Component.text(
                            "（この退避のファイルは取り出す前のままです。渡すと複製になります）",
                            NamedTextColor.RED));
                }
            }
        }
        plugin.getLogger().info("[救出] " + rescue.targetName() + " の退避を操作: "
                + entry.path().getFileName() + switch (result) {
                    case DONE -> "（完了）";
                    case KEPT -> "（残りあり）";
                    case FAILED -> "（書き戻し失敗）";
                });
    }
}
