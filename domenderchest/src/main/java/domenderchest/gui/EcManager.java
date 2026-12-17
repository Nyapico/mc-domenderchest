package domenderchest.gui;

import domenderchest.DomEnderChestPlugin;
import domenderchest.EcConfig;
import domenderchest.storage.EcRecord;
import domenderchest.storage.EcStorage;
import domenderchest.storage.ItemCodec;
import domenderchest.unlock.PlayerLevels;
import domenderchest.unlock.UnlockCalculator;
import domenderchest.unlock.UnlockRule;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

/**
 * GUI の開閉と保存を全部ここで握る。事故対策の本体。
 *
 * <ul>
 *   <li>1 人 1 セッション。2 つ開かせない</li>
 *   <li>クリック / ドラッグのたびに<b>次 tick で本物のエンダーチェストへ書き戻す</b>
 *       （書き戻しの取りこぼしを 1 tick に抑える）</li>
 *   <li>下 3 段は debounce して非同期保存。退出 / 死亡 / 停止では同期保存</li>
 *   <li>読めなかったら<b>開かない</b>。空の GUI を見せて、閉じたときに空で上書きしない</li>
 *   <li>保存に失敗したら救出ファイルへ退避。参加時に版を照合して自動復元、競合は運営に通知</li>
 *   <li>保存が走っている間も開かせない（DB はまだ古い中身。1.2.2）</li>
 * </ul>
 */
public final class EcManager {

    private final DomEnderChestPlugin plugin;
    private final Map<UUID, EcSession> sessions = new ConcurrentHashMap<>();
    /** 読み込み中。二重に /ec を叩かれても 1 回しか読まない */
    private final Set<UUID> loading = ConcurrentHashMap.newKeySet();
    /** 参加したサーバー tick。メインスレッドで記録・参照する。 */
    private final Map<UUID, Integer> joinedAt = new HashMap<>();
    /** 読み込み開始後の再参加・自動復元で、古い読込結果を開かせない。メインスレッド専用。 */
    private final Map<UUID, Object> openEpoch = new HashMap<>();
    /** 自動復元の予約から終了まで。非同期タスクが始まる前から開封を止める。 */
    private final Set<UUID> restoring = ConcurrentHashMap.newKeySet();
    /** 保存に失敗して未解決のもの。解決するまで開かせない */
    private final Map<UUID, Pending> pending = new ConcurrentHashMap<>();
    /** レベルの簡易キャッシュ */
    private final Map<UUID, Cached> levelCache = new ConcurrentHashMap<>();

    private final NamespacedKey fillerKey;
    private ItemStack[] fillerCache;

    /**
     * UUID ごとの保存ロック。<b>同じ人の保存を同時に走らせない（単一飛行）。</b>
     *
     * <p>これが無いと、debounce 保存・退出時の保存・再試行タスクが重なったときに
     * 後発が {@code rev} 不一致（stale）で弾かれ、そのたび救出ファイルが1枚増える。
     * 実測でも、近接して落ちた5ペアは<b>全部が同一サーバー内</b>の 12〜48 秒差だった。
     */
    private final java.util.concurrent.ConcurrentHashMap<UUID, java.util.concurrent.locks.ReentrantLock> saveLocks =
            new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * 非同期保存の単一飛行。依頼は<b>画面（record）ごと</b>に持ち、走行中に来たら最新の 1 件に畳む。
     * 1.2.1 までは UUID の印だけを持ち、最初の record を握ったまま書き直していた（後の画面の変更が消える）。
     */
    private final SaveQueue<SaveRequest> queue;

    /**
     * メインスレッド（退出・死亡）で保存ロックを待つ上限。<b>取れなければ単独では進まない</b>。
     * 1.2.1 までは取れないと単独で進み、並んだ保存が版を上げた後の古い中身が新しい版で通っていた。
     */
    private static final long LOCK_WAIT_MAIN_MILLIS = 2_000L;
    /** 非同期の保存・再試行がロックを待つ上限。 */
    private static final long LOCK_WAIT_ASYNC_MILLIS = 30_000L;
    /** 停止時に走行中の保存を待つ上限。過ぎたぶんは救出ファイルへ。 */
    private static final long SHUTDOWN_WAIT_MILLIS = 10_000L;

    private volatile boolean shuttingDown = false;

    private record SaveRequest(EcRecord record, Player player) {
    }

    private static final class Pending {
        volatile EcRecord record;
        int attempts;
        /** 衝突して救出ファイルへ逃がそうとしたが書けなかった。保存は試さず救出だけやり直す */
        volatile boolean rescueOnly;

        Pending(EcRecord record) {
            this.record = record;
        }
    }

    private static final class Cached {
        final PlayerLevels levels;
        final long at;

        Cached(PlayerLevels levels) {
            this.levels = levels;
            this.at = System.currentTimeMillis();
        }
    }

    public EcManager(DomEnderChestPlugin plugin) {
        this.plugin = plugin;
        this.fillerKey = new NamespacedKey(plugin, "locked");
        this.queue = new SaveQueue<>(
                task -> Bukkit.getScheduler().runTaskAsynchronously(plugin, task),
                (id, req) -> saveNow(req.record(), req.player(), "通常", LOCK_WAIT_ASYNC_MILLIS, false),
                (id, e) -> plugin.getLogger().log(Level.SEVERE, "保存の非同期処理で例外: " + id, e));
    }

    private File rescueDir() {
        return new File(plugin.getDataFolder(), "rescue");
    }

    /** 保存が走っている／待っている／ロックを誰かが握っている */
    private boolean saveBusy(UUID uuid) {
        if (queue.busy(uuid)) {
            return true;
        }
        java.util.concurrent.locks.ReentrantLock lock = saveLocks.get(uuid);
        return lock != null && lock.isLocked();
    }

    /**
     * 開かせない理由。開いてよければ null。<b>メインスレッドから。</b>
     *
     * <ul>
     *   <li>保存待ち（失敗して再試行中、または救出ファイルも書けなかった）</li>
     *   <li>保存中（閉じた直後。DB はまだ古い中身なので、読むと取り出した物がもう一度見える）</li>
     *   <li>参加直後、または救出ファイルの自動復元中</li>
     * </ul>
     */
    private String blockedReason(UUID uuid) {
        if (restoring.contains(uuid)) {
            return "&e前回の中身を復元中です。少し待ってからどうぞ。";
        }
        Integer joined = joinedAt.get(uuid);
        if (joined != null && Integer.toUnsignedLong(Bukkit.getCurrentTick() - joined)
                < plugin.config().joinDelayTicks) {
            return "&7読み込み中です。少し待ってから開いてください。";
        }
        if (pending.containsKey(uuid)) {
            return "&c前回の保存がまだ終わっていません。少し待ってからもう一度どうぞ。";
        }
        if (saveBusy(uuid)) {
            return "&e保存中です。少し待ってからどうぞ。";
        }
        return null;
    }

    public void recordJoin(UUID uuid) {
        joinedAt.put(uuid, Bukkit.getCurrentTick());
        openEpoch.put(uuid, new Object());
    }

    public void forgetJoin(UUID uuid) {
        joinedAt.remove(uuid);
        openEpoch.remove(uuid);
    }

    /** メインスレッドで、非同期タスクの投入より先に呼ぶ。 */
    public boolean beginRestore(UUID uuid) {
        if (shuttingDown || sessions.containsKey(uuid) || !restoring.add(uuid)) {
            return false;
        }
        openEpoch.put(uuid, new Object());
        return true;
    }

    public void endRestore(UUID uuid) {
        restoring.remove(uuid);
    }

    /** 通常保存と同じ UUID ロック内で自動復元する。復元予約中は open() も止まる。 */
    public boolean withSaveLock(UUID uuid, Runnable action) throws InterruptedException {
        java.util.concurrent.locks.ReentrantLock lock =
                saveLocks.computeIfAbsent(uuid, k -> new java.util.concurrent.locks.ReentrantLock());
        if (!lock.tryLock(LOCK_WAIT_ASYNC_MILLIS, java.util.concurrent.TimeUnit.MILLISECONDS)) {
            return false;
        }
        try {
            if (shuttingDown) {
                return false;
            }
            action.run();
            return true;
        } finally {
            lock.unlock();
        }
    }

    // ------------------------------------------------------------------ 開く

    /** /ec から呼ぶ。読み込みは非同期、GUI の生成は同期 */
    public void open(Player player) {
        UUID uuid = player.getUniqueId();

        EcSession existing = sessions.get(uuid);
        if (existing != null) {
            // 既に開いている。新しく作らず同じものを開き直す（2 つ作ると中身が混ざる）
            player.openInventory(existing.inventory());
            return;
        }
        if (shuttingDown) {
            return;
        }
        String blocked = blockedReason(uuid);
        if (blocked != null) {
            msg(player, blocked);
            return;
        }
        if (!loading.add(uuid)) {
            msg(player, "&7読み込み中です。");
            return;
        }

        Object epoch = openEpoch.get(uuid);
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            EcRecord record;
            try {
                record = plugin.storage().load(uuid);
            } catch (Exception e) {
                loading.remove(uuid);
                plugin.getLogger().log(Level.SEVERE, "読み込みに失敗: " + uuid, e);
                Bukkit.getScheduler().runTask(plugin, () ->
                        msg(player, "&cエンダーチェストを読み込めませんでした。"
                                + "中身を失わないため開きません。時間をおいてもう一度どうぞ。"));
                return;
            }

            PlayerLevels levels = levels(uuid);
            int before = record.unlockedRows();
            record.raiseUnlockedRows(plugin.config().calculator.ratchet(before, levels));
            boolean grew = record.unlockedRows() > before;

            Bukkit.getScheduler().runTask(plugin, () -> {
                loading.remove(uuid);
                if (!player.isOnline() || openEpoch.get(uuid) != epoch) {
                    // この読み込みの後に再参加または自動復元が始まった。読んだ中身は使わない。
                    return;
                }
                if (sessions.containsKey(uuid)) {
                    // 読んでいる間に別経路で開かれていた。読んだ方は捨てる
                    player.openInventory(sessions.get(uuid).inventory());
                    return;
                }
                // 読んでいる間に保存待ち・救出ができていたら、読んだ中身は古い。開かない
                String late = shuttingDown ? "" : blockedReason(uuid);
                if (late != null) {
                    if (!late.isEmpty()) {
                        msg(player, late);
                    }
                    return;
                }
                EcSession session = build(player, record, record.unlockedRows());
                sessions.put(uuid, session);
                player.openInventory(session.inventory());
                if (grew) {
                    // 段数が増えていたら DB にも残す（ここでラチェットが確定する）
                    markDirty(session);
                    msg(player, "&a" + record.unlockedRows() + " 段目まで解放されました（"
                            + record.unlockedRows() * UnlockCalculator.SLOTS_PER_ROW + " 枠）。");
                }
            });
        });
    }

    private EcSession build(Player player, EcRecord record, int unlockedRows) {
        EcSession session = new EcSession(player.getUniqueId(), record, unlockedRows);
        Component title = LegacyComponentSerializer.legacySection()
                .deserialize(plugin.config().title);
        Inventory inv = Bukkit.createInventory(session.holder(),
                UnlockCalculator.MAX_ROWS * UnlockCalculator.SLOTS_PER_ROW, title);
        session.attach(inv);

        // 上 3 段: 本物のミラー
        Inventory real = player.getEnderChest();
        int mirror = Math.min(UnlockCalculator.MIRROR_SLOTS, real.getSize());
        for (int i = 0; i < mirror; i++) {
            ItemStack item = real.getItem(i);
            inv.setItem(i, item == null ? null : item.clone());
        }

        // 下 3 段: 独自保存 / 未解放は板ガラス
        ItemStack[] extra = record.extra();
        for (int i = 0; i < UnlockCalculator.EXTRA_SLOTS; i++) {
            int slot = UnlockCalculator.MIRROR_SLOTS + i;
            if (UnlockCalculator.isLocked(slot, unlockedRows)) {
                inv.setItem(slot, filler(slot / UnlockCalculator.SLOTS_PER_ROW + 1));
            } else {
                ItemStack item = extra[i];
                inv.setItem(slot, item == null ? null : item.clone());
            }
        }
        return session;
    }

    // -------------------------------------------------------------- 書き戻し

    /**
     * GUI → 本物のエンダーチェスト + record。<b>メインスレッドからのみ。</b>
     *
     * 本物への書き戻しはメモリ上の操作なので失敗しない。ここを毎回通すことで、
     * サーバーが落ちても「GUI に入れたはずのものが消える」「取り出したはずのものが残る」
     * の両方が 1 tick ぶんに収まる。
     */
    public void syncOut(EcSession session, Player player) {
        if (player == null) {
            // 退出処理の途中では Bukkit.getPlayer が null を返すことがある。
            // 呼び出し側が持っている Player を必ず渡すこと（ここで諦めると本物へ書き戻せない）
            player = Bukkit.getPlayer(session.uuid());
        }
        Inventory inv = session.inventory();
        if (inv == null) {
            return;
        }
        if (player != null) {
            Inventory real = player.getEnderChest();
            int mirror = Math.min(UnlockCalculator.MIRROR_SLOTS, real.getSize());
            for (int i = 0; i < mirror; i++) {
                ItemStack item = inv.getItem(i);
                real.setItem(i, (item == null || isFiller(item)) ? null : item.clone());
            }
        }
        // 非同期の保存が extraCopy() を読んでいる最中に書き換えないよう排他する
        synchronized (session.record()) {
            ItemStack[] extra = session.record().extra();
            for (int i = 0; i < UnlockCalculator.EXTRA_SLOTS; i++) {
                int slot = UnlockCalculator.MIRROR_SLOTS + i;
                if (UnlockCalculator.isLocked(slot, session.unlockedRows())) {
                    // 未解放の段は板ガラスが刺さっている。record 側は触らない
                    continue;
                }
                ItemStack item = inv.getItem(slot);
                extra[i] = (item == null || isFiller(item)) ? null : item.clone();
            }
        }
    }

    /** クリック / ドラッグの直後に呼ぶ。次 tick に 1 回だけ書き戻す */
    public void scheduleSync(EcSession session) {
        if (!session.syncQueued.compareAndSet(false, true)) {
            return;
        }
        Bukkit.getScheduler().runTask(plugin, () -> {
            session.syncQueued.set(false);
            if (session.closed.get()) {
                return;
            }
            syncOut(session, Bukkit.getPlayer(session.uuid()));
            markDirty(session);
        });
    }

    private void markDirty(EcSession session) {
        session.dirty.set(true);
        if (!session.flushQueued.compareAndSet(false, true)) {
            return;
        }
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            session.flushQueued.set(false);
            if (session.dirty.compareAndSet(true, false)) {
                saveAsync(session.record(), Bukkit.getPlayer(session.uuid()));
            }
        }, plugin.config().debounceTicks);
    }

    // ---------------------------------------------------------------- 閉じる

    /** InventoryCloseEvent から。中身は確定しているので同期で書き戻す */
    public void handleClose(Player player, EcSession session, boolean synchronous) {
        if (!session.closed.compareAndSet(false, true)) {
            return;
        }
        sessions.remove(session.uuid(), session);
        syncOut(session, player);
        session.dirty.set(false);
        if (synchronous) {
            saveNow(session.record(), player, "切断・停止", LOCK_WAIT_MAIN_MILLIS, true);
        } else {
            saveAsync(session.record(), player);
        }
    }

    /** 退出 / 死亡 / 停止から。<b>同期保存</b>してから GUI を閉じる */
    public void closeAndSaveNow(Player player, String why) {
        EcSession session = sessions.get(player.getUniqueId());
        if (session == null) {
            return;
        }
        if (!session.closed.compareAndSet(false, true)) {
            return;
        }
        sessions.remove(session.uuid(), session);
        syncOut(session, player);
        session.dirty.set(false);
        // ここはメインスレッドを止めてでも書く。落ちてからでは書けない
        saveNow(session.record(), player, why, LOCK_WAIT_MAIN_MILLIS, true);
        try {
            player.closeInventory();
        } catch (Exception ignored) {
            // 退出処理の途中だと閉じられないことがある。書き戻しは済んでいるので問題ない
        }
    }

    // ------------------------------------------------------------------ 保存

    private void saveAsync(EcRecord record, Player player) {
        queue.request(record.uuid(), new SaveRequest(record, player));
    }

    /**
     * ロックを取って 1 回保存する。
     *
     * <p><b>ロックを取れなければ単独では進まない。</b>保存待ち（{@link #pending}）に積んで再試行へ回す。
     * 保存待ちの間は開かせないので、DB の古い中身が見えることも、古い中身が新しい版で通ることもない。
     *
     * @param waitMillis ロックを待つ上限
     * @param requeue    取れなかったとき、非同期の保存列にも積む（メインスレッドから。再試行の 30 秒を待たない）
     */
    private void saveNow(EcRecord record, Player player, String why, long waitMillis, boolean requeue) {
        java.util.concurrent.locks.ReentrantLock lock =
                saveLocks.computeIfAbsent(record.uuid(), k -> new java.util.concurrent.locks.ReentrantLock());
        boolean held = false;
        try {
            held = lock.tryLock(Math.max(0L, waitMillis), java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (!held) {
            plugin.getLogger().warning("保存ロックを取れなかったので保存待ちに回す（" + why + "）: " + record.uuid());
            markPending(record);
            if (requeue && !shuttingDown) {
                saveAsync(record, player);
            }
            return;
        }
        try {
            saveLocked(record, player, why);
        } finally {
            lock.unlock();
        }
    }

    /** 保存待ちに積む（既にあれば record を差し替えて回数は引き継ぐ） */
    private Pending markPending(EcRecord record) {
        return pending.compute(record.uuid(), (k, p) -> {
            if (p == null) {
                return new Pending(record);
            }
            p.record = record;
            return p;
        });
    }

    /** 保存待ちから外す。<b>同じ record のときだけ</b>（別の record の未解決を消さない） */
    private void clearPending(EcRecord record) {
        pending.computeIfPresent(record.uuid(), (k, p) -> p.record == record ? null : p);
    }

    private void saveLocked(EcRecord record, Player player, String why) {
        try {
            plugin.storage().save(record);
            clearPending(record);
        } catch (EcStorage.StaleWriteException e) {
            // 再試行しても直らない。中身を救出ファイルへ逃がして人間に渡す
            plugin.getLogger().log(Level.SEVERE, "保存が衝突した（" + why + "）: " + record.uuid(), e);
            boolean rescued = rescue(record, "stale");
            if (rescued) {
                // 退避できたので開封は許可し、運営に照合を依頼する
                clearPending(record);
            } else {
                // 救出ファイルも書けない。保存待ちに残して開かせず、救出だけやり直す
                markPending(record).rescueOnly = true;
            }
            notifyLost(player, rescued);
        } catch (Exception e) {
            plugin.getLogger().log(Level.SEVERE, "保存に失敗（" + why + "）: " + record.uuid(), e);
            Pending p = markPending(record);
            p.attempts++;
            if (p.attempts > plugin.config().retry) {
                boolean rescued = rescue(record, "failed");
                if (rescued) {
                    clearPending(record);
                } else {
                    // 救出ファイルも書けない。保存待ちに残す（次の再試行で保存も救出も試す）
                    plugin.getLogger().severe("救出ファイルも書けないので保存待ちに残す: " + record.uuid());
                }
                notifyLost(player, rescued);
            }
        }
    }

    /** 再試行タスク（EcManager#startRetryTask から定期実行） */
    public void retryPending() {
        if (pending.isEmpty() || shuttingDown) {
            return;
        }
        for (Map.Entry<UUID, Pending> e : new HashMap<>(pending).entrySet()) {
            Pending p = e.getValue();
            EcRecord record = p.record;
            if (!p.rescueOnly) {
                saveNow(record, Bukkit.getPlayer(e.getKey()), "再試行", LOCK_WAIT_MAIN_MILLIS, false);
                continue;
            }
            java.util.concurrent.locks.ReentrantLock lock =
                    saveLocks.computeIfAbsent(record.uuid(), k -> new java.util.concurrent.locks.ReentrantLock());
            if (!lock.tryLock()) {
                continue;
            }
            try {
                if (pending.get(e.getKey()) == p && rescue(record, "stale")) {
                    clearPending(record);
                }
            } finally {
                lock.unlock();
            }
        }
    }

    /**
     * 保存できなかった下 3 段の中身をファイルに落とす。書けたら true。
     * 参加時に DB と版が一致すれば自動復元し、不一致なら運営の照合へ回す。
     */
    private boolean rescue(EcRecord record, String tag) {
        try {
            File dir = rescueDir();
            if (!dir.isDirectory() && !dir.mkdirs()) {
                plugin.getLogger().severe("救出ディレクトリを作れない: " + dir);
                return false;
            }
            EcRecord.Snapshot snap = record.snapshot();
            byte[] blob = ItemCodec.encode(snap.items());
            YamlConfiguration yml = new YamlConfiguration();
            yml.set("uuid", record.uuid().toString());
            yml.set("unlocked-rows", snap.unlockedRows());
            yml.set("rev", snap.rev());
            yml.set("reason", tag);
            yml.set("saved-at", System.currentTimeMillis());
            yml.set("data", blob == null ? null : Base64.getEncoder().encodeToString(blob));
            File out = new File(dir, record.uuid() + "-" + System.currentTimeMillis() + ".yml");
            // 同じミリ秒に 2 枚目が来ても上書きしない（既存の救出ファイルは消さない）
            for (int i = 1; out.exists(); i++) {
                out = new File(dir, record.uuid() + "-" + System.currentTimeMillis() + "-" + i + ".yml");
            }
            Files.writeString(out.toPath(), yml.saveToString(), StandardCharsets.UTF_8,
                    java.nio.file.StandardOpenOption.CREATE_NEW, java.nio.file.StandardOpenOption.WRITE);
            plugin.getLogger().severe("下 3 段の中身を救出ファイルへ退避した: " + out.getAbsolutePath());
            if (plugin.autoRestore() != null) {
                plugin.autoRestore().notifySavedRescue(out.toPath(), record.uuid(), snap.rev(), tag);
            }
            return true;
        } catch (Exception e) {
            plugin.getLogger().log(Level.SEVERE, "救出ファイルも書けなかった: " + record.uuid(), e);
            return false;
        }
    }

    /** 停止時の最後の手段。救出ファイルも書けなければ、中身をログに残す（消さないため） */
    private void rescueOrLog(EcRecord record, String tag) {
        if (rescue(record, tag)) {
            return;
        }
        try {
            EcRecord.Snapshot snap = record.snapshot();
            byte[] blob = ItemCodec.encode(snap.items());
            plugin.getLogger().severe("[救出不能] uuid=" + record.uuid() + " rev=" + snap.rev()
                    + " rows=" + snap.unlockedRows() + " reason=" + tag + " data="
                    + (blob == null ? "" : Base64.getEncoder().encodeToString(blob)));
        } catch (Exception e) {
            plugin.getLogger().log(Level.SEVERE, "下 3 段の中身をログにも残せなかった: " + record.uuid(), e);
        }
    }

    private void notifyLost(Player player, boolean rescued) {
        if (player == null || !plugin.isEnabled()) {
            return;   // 無効化の途中はタスクを積めない（積むと例外で停止処理が止まる）
        }
        try {
            Bukkit.getScheduler().runTask(plugin, () ->
                    msg(player, rescued
                            ? "&cエンダーチェストの下 3 段の保存に失敗しました。"
                                + "中身は退避済みで、運営に自動で通知されています。"
                            : "&cエンダーチェストの下 3 段の保存に失敗しました。"
                                + "中身を保持して再試行しています。"));
        } catch (RuntimeException ignored) {
            // 知らせられないだけ。中身は退避済み／保存待ち
        }
    }

    /** /ec reload 用。保存が走っていない・待っていない */
    public boolean saveIdle() {
        if (!queue.idle() || !pending.isEmpty() || !restoring.isEmpty()) {
            return false;
        }
        for (java.util.concurrent.locks.ReentrantLock lock : saveLocks.values()) {
            if (lock.isLocked()) {
                return false;
            }
        }
        return true;
    }

    /**
     * サーバー停止 / プラグイン無効化。開いている全員ぶんを同期で書き切り、
     * <b>走っている非同期の保存も上限付きで待つ</b>。終わらなかったものは救出ファイルへ。
     * 1.2.1 までは走行中の保存を待たずに DB 接続を閉じ、その保存が失われていた。
     */
    public void shutdown() {
        shuttingDown = true;
        // CraftAsyncScheduler が停止中に起動しないタスクも、依頼を直接回収する。
        queue.close();
        long deadline = System.currentTimeMillis() + SHUTDOWN_WAIT_MILLIS;
        for (EcSession session : new ArrayList<>(sessions.values())) {
            if (!session.closed.compareAndSet(false, true)) {
                continue;
            }
            sessions.remove(session.uuid(), session);
            Player player = Bukkit.getPlayer(session.uuid());
            syncOut(session, player);
            session.dirty.set(false);
            saveNow(session.record(), player, "停止", LOCK_WAIT_MAIN_MILLIS, false);
            if (player != null) {
                try {
                    player.closeInventory();
                } catch (Exception ignored) {
                    // 書き戻しは済んでいる
                }
            }
        }
        sessions.clear();

        // 未着手の依頼は非同期スケジューラを経由せず、このメインスレッドで書く。
        for (SaveRequest req : queue.takeQueued()) {
            saveNow(req.record(), req.player(), "停止・キュー待ち",
                    Math.max(0L, deadline - System.currentTimeMillis()), false);
        }
        // 再試行待ちも 1 回だけ同期で試す。衝突済みのものは DB に再投入しない。
        for (Pending p : new ArrayList<>(pending.values())) {
            if (!p.rescueOnly) {
                saveNow(p.record, Bukkit.getPlayer(p.record.uuid()), "停止・再試行",
                        Math.max(0L, deadline - System.currentTimeMillis()), false);
            }
        }

        boolean idle = awaitSavesIdle(deadline - System.currentTimeMillis());
        if (!idle) {
            plugin.getLogger().severe("停止までに終わらなかった保存がある。救出ファイルへ回す。");
        }

        // 終わらなかったもの・未解決のものは全部ファイルへ（同じ record は 1 回だけ）
        java.util.Map<EcRecord, Boolean> done = new java.util.IdentityHashMap<>();
        for (SaveRequest req : queue.unfinished()) {
            if (done.put(req.record(), Boolean.TRUE) == null) {
                rescueOrLog(req.record(), "shutdown-unfinished");
            }
        }
        for (Pending p : new ArrayList<>(pending.values())) {
            if (done.put(p.record, Boolean.TRUE) == null) {
                rescueOrLog(p.record, "shutdown");
            }
        }
        pending.clear();
    }

    private boolean awaitSavesIdle(long timeoutMillis) {
        long deadline = System.currentTimeMillis() + Math.max(0L, timeoutMillis);
        if (!queue.awaitIdle(timeoutMillis)) {
            return false;
        }
        // 再試行タスクが握っているロックも待つ
        for (java.util.concurrent.locks.ReentrantLock lock : saveLocks.values()) {
            while (lock.isLocked()) {
                if (System.currentTimeMillis() >= deadline) {
                    return false;
                }
                try {
                    Thread.sleep(20L);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
        }
        return true;
    }

    // ------------------------------------------------------------ レベル取得

    private PlayerLevels levels(UUID uuid) {
        long ttl = plugin.config().levelCacheMillis;
        Cached c = levelCache.get(uuid);
        if (c != null && ttl > 0 && System.currentTimeMillis() - c.at < ttl) {
            return c.levels;
        }
        PlayerLevels levels = plugin.levelSource().fetch(uuid);
        levelCache.put(uuid, new Cached(levels));
        return levels;
    }

    public void forgetLevels(UUID uuid) {
        levelCache.remove(uuid);
    }

    // ---------------------------------------------------------------- 板ガラス

    /** 未解放の段に置く板ガラス。段ごとに条件を lore に書く */
    private ItemStack filler(int row) {
        if (fillerCache == null) {
            fillerCache = new ItemStack[UnlockCalculator.MAX_ROWS + 1];
        }
        int idx = Math.max(0, Math.min(UnlockCalculator.MAX_ROWS, row));
        if (fillerCache[idx] != null) {
            return fillerCache[idx].clone();
        }
        EcConfig cfg = plugin.config();
        ItemStack item = new ItemStack(cfg.lockedMaterial);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.displayName(LegacyComponentSerializer.legacySection()
                    .deserialize(cfg.lockedName + " （" + idx + " 段目）"));
            List<Component> lore = new ArrayList<>();
            UnlockRule rule = cfg.calculator.ruleFor(idx);
            if (rule != null) {
                lore.add(LegacyComponentSerializer.legacySection()
                        .deserialize("§7" + rule.describe() + " のどれか 1 つ"));
            }
            lore.add(LegacyComponentSerializer.legacySection()
                    .deserialize("§8一度開いた段は二度と閉じません"));
            meta.lore(lore);
            // ★ 板ガラスであることの印。見た目が同じ別のガラスと混ざらない。
            //   PDC が違うので isSimilar にならず、シフトクリックで重なることもない。
            meta.getPersistentDataContainer().set(fillerKey, PersistentDataType.BYTE, (byte) 1);
            item.setItemMeta(meta);
        }
        fillerCache[idx] = item;
        return item.clone();
    }

    /** この板ガラスか。保存側に混入させない・持ち出させない */
    public boolean isFiller(ItemStack item) {
        if (item == null || item.getType() != plugin.config().lockedMaterial) {
            return false;
        }
        ItemMeta meta = item.getItemMeta();
        return meta != null
                && meta.getPersistentDataContainer().has(fillerKey, PersistentDataType.BYTE);
    }

    public void clearFillerCache() {
        fillerCache = null;
    }

    // ------------------------------------------------------------------ 雑多

    public EcSession sessionOf(UUID uuid) {
        return sessions.get(uuid);
    }

    public int openCount() {
        return sessions.size();
    }

    public int pendingCount() {
        return pending.size();
    }

    public static void msg(Player player, String legacy) {
        player.sendMessage(LegacyComponentSerializer.legacySection()
                .deserialize("§d[EC] §r" + legacy.replace('&', '§')));
    }
}
