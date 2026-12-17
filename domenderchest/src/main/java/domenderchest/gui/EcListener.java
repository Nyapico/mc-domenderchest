package domenderchest.gui;

import domenderchest.DomEnderChestPlugin;
import domenderchest.unlock.UnlockCalculator;
import domenderchest.unlock.UnlockRule;
import org.bukkit.Material;
import org.bukkit.Bukkit;
import org.bukkit.block.Block;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * GUI の操作を受ける。
 *
 * <p>判定は必ず {@link EcHolder} で行う。<b>タイトルは一切見ない。</b>
 * さらにホルダーが指すセッションが「いま登録されているセッションそのもの」であることまで
 * 確認する。古い GUI が残っていても操作は通らない。
 */
public final class EcListener implements Listener {

    private final DomEnderChestPlugin plugin;
    private final EcManager manager;
    /** 未解放メッセージの連打を抑える */
    private final Map<UUID, Long> lastWarn = new HashMap<>();

    public EcListener(DomEnderChestPlugin plugin, EcManager manager) {
        this.plugin = plugin;
        this.manager = manager;
    }

    private EcSession sessionOf(Inventory top, HumanEntity who) {
        InventoryHolder holder = top == null ? null : top.getHolder(false);
        if (!(holder instanceof EcHolder ec)) {
            return null;
        }
        EcSession session = ec.session();
        // 同一性で確認する。登録済みのものと違えば、開きっぱなしの古い GUI
        if (manager.sessionOf(who.getUniqueId()) != session) {
            return null;
        }
        return session;
    }

    private boolean isOurStaleGui(Inventory top) {
        return top != null && top.getHolder(false) instanceof EcHolder;
    }

    /**
     * 置いてあるエンダーチェストの<b>ブロック</b>を右クリックしたとき。
     *
     * <p>バニラの 27 枠を開かせず、{@code /ec} と<b>まったく同じ入口</b>
     * （{@link EcManager#open(Player)}）へ合流させる。セッション管理・書き戻し・
     * 救出・ラチェットは全部その先が握っているので、<b>ここで新しい経路は作らない</b>。
     * 二重管理にすると「GUI が 2 つ開いて中身が混ざる」事故が戻ってくる。
     *
     * <p>優先度と {@code ignoreCancelled} の決め方:
     * <ul>
     *   <li>{@code HIGHEST} … WorldGuard / LWC などの保護プラグインが判定を終えた後に走る。
     *       MONITOR は結果を書き換える場所ではないので使わない</li>
     *   <li>{@code ignoreCancelled = true} … {@code PlayerInteractEvent#isCancelled()} は
     *       {@code useInteractedBlock() == DENY} と同義（javap で確認済み）。
     *       つまり「保護プラグインがブロックへの干渉を禁じた」ときは<b>こちらも開かない</b>。
     *       開けてしまうと保護区で他人のチェストを開ける…ではなく、
     *       「バニラでは開けない場所でこの GUI だけ開ける」という食い違いになる</li>
     * </ul>
     */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInteract(PlayerInteractEvent event) {
        if (!plugin.config().blockRedirect) {
            return;
        }
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK) {
            return;
        }
        // 右クリック 1 回でメインハンド / オフハンドの 2 回飛んでくる。メインハンドだけ見る
        if (event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        Block block = event.getClickedBlock();
        if (block == null || block.getType() != Material.ENDER_CHEST) {
            return;
        }
        Player player = event.getPlayer();

        // シフト右クリック中に手へ何か持っていたら、それは「置く / 使う」操作。横取りしない。
        // （バニラも同じ条件でコンテナを開かない。手ぶらのシフト右クリックは開く）
        if (player.isSneaking() && (hasItem(player.getInventory().getItemInMainHand())
                || hasItem(player.getInventory().getItemInOffHand()))) {
            return;
        }

        // /ec と同じ権限で判定する。持っていない人からは何も奪わず、バニラの 27 枠のまま
        if (!player.hasPermission("domenderchest.use")) {
            return;
        }

        String denied = deniedTag(player);
        if (denied != null) {
            // 戦闘中など。バニラの 27 枠も開かせない（ここで通すと結局補給できてしまう）
            event.setCancelled(true);
            EcManager.msg(player, plugin.config().blockDenyMessage);
            return;
        }

        // setCancelled(true) は useInteractedBlock と useItemInHand の<b>両方</b>を DENY にする
        // （javap で確認済み）。ブロックの開封も、手に持ったものの設置も起きない
        event.setCancelled(true);
        manager.open(player);
    }

    private static boolean hasItem(ItemStack item) {
        return item != null && !item.getType().isAir();
    }

    /** block.deny-tags のうち、いま持っているもの。無ければ null */
    private String deniedTag(Player player) {
        if (plugin.config().blockDenyTags.isEmpty()) {
            return null;
        }
        for (String tag : player.getScoreboardTags()) {
            if (plugin.config().blockDenyTags.contains(tag)) {
                return tag;
            }
        }
        return null;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onClick(InventoryClickEvent event) {
        Inventory top = event.getView().getTopInventory();
        if (!isOurStaleGui(top)) {
            return;
        }
        HumanEntity who = event.getWhoClicked();
        EcSession session = sessionOf(top, who);
        if (session == null) {
            // 自分の GUI の形はしているが登録が無い。触らせずに閉じる
            event.setCancelled(true);
            who.closeInventory();
            return;
        }

        // 板ガラスは掴ませない・押し込ませない
        if (manager.isFiller(event.getCurrentItem()) || manager.isFiller(event.getCursor())) {
            event.setCancelled(true);
            return;
        }
        if (event.getClick() == ClickType.NUMBER_KEY && event.getHotbarButton() >= 0) {
            ItemStack hotbar = who.getInventory().getItem(event.getHotbarButton());
            if (manager.isFiller(hotbar)) {
                event.setCancelled(true);
                return;
            }
        }

        int raw = event.getRawSlot();
        if (raw >= 0 && raw < top.getSize()
                && UnlockCalculator.isLocked(raw, session.unlockedRows())) {
            event.setCancelled(true);
            warn(who, raw);
            return;
        }

        // ここまで来たものは通す。次 tick に本物へ書き戻す
        manager.scheduleSync(session);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDrag(InventoryDragEvent event) {
        Inventory top = event.getView().getTopInventory();
        if (!isOurStaleGui(top)) {
            return;
        }
        HumanEntity who = event.getWhoClicked();
        EcSession session = sessionOf(top, who);
        if (session == null) {
            event.setCancelled(true);
            who.closeInventory();
            return;
        }
        if (manager.isFiller(event.getOldCursor()) || manager.isFiller(event.getCursor())) {
            event.setCancelled(true);
            return;
        }
        for (int raw : event.getRawSlots()) {
            if (raw < top.getSize() && UnlockCalculator.isLocked(raw, session.unlockedRows())) {
                // 1 枠でも未解放に掛かったらドラッグ全体を止める（部分適用させない）
                event.setCancelled(true);
                warn(who, raw);
                return;
            }
        }
        manager.scheduleSync(session);
    }

    /** 閉じたら確定。中身はこの時点で読める */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onClose(InventoryCloseEvent event) {
        Inventory top = event.getInventory();
        if (!(top.getHolder(false) instanceof EcHolder ec)) {
            return;
        }
        if (!(event.getPlayer() instanceof Player player)) {
            return;
        }
        boolean synchronous = event.getReason() == InventoryCloseEvent.Reason.DISCONNECT
                || Bukkit.isStopping();
        manager.handleClose(player, ec.session(), synchronous);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onJoin(PlayerJoinEvent event) {
        manager.recordJoin(event.getPlayer().getUniqueId());
    }

    /**
     * 退出。<b>MySqlPlayerBridge より先に走らせる</b>ために LOWEST。
     * MPB は退出時に本物のエンダーチェストを DB へ書くので、その前に書き戻しておく。
     * （書き戻し自体はクリックのたびに済んでいるので順序が崩れても致命傷にはならない。
     * これは二重の保険）
     */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        manager.closeAndSaveNow(player, "退出");
        manager.forgetLevels(player.getUniqueId());
        manager.forgetJoin(player.getUniqueId());
        lastWarn.remove(player.getUniqueId());
    }

    /**
     * 死亡。GUI の中身はプレイヤーインベントリではないのでドロップ対象ではないが、
     * 「drop が closeContainer より先に来る」型の事故を避けるため、
     * ドロップ計算より前（LOWEST）で確実に閉じて書き切る。
     */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onDeath(PlayerDeathEvent event) {
        manager.closeAndSaveNow(event.getEntity(), "死亡");
    }

    private void warn(HumanEntity who, int raw) {
        if (!(who instanceof Player player)) {
            return;
        }
        long now = System.currentTimeMillis();
        Long last = lastWarn.get(player.getUniqueId());
        if (last != null && now - last < 1500L) {
            return;
        }
        lastWarn.put(player.getUniqueId(), now);
        int row = raw / UnlockCalculator.SLOTS_PER_ROW + 1;
        UnlockRule rule = plugin.config().calculator.ruleFor(row);
        String cond = rule == null ? "解放条件なし" : rule.describe() + " のどれか 1 つ";
        EcManager.msg(player, "&7" + row + " 段目は未解放です。&f" + cond);
    }
}
