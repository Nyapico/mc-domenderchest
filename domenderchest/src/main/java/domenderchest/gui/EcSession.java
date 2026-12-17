package domenderchest.gui;

import domenderchest.storage.EcRecord;
import org.bukkit.inventory.Inventory;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 1 人ぶんの「いま開いている GUI」。
 *
 * <p>プレイヤー 1 人につき同時に 1 つしか存在しない（{@link EcManager} が保証する）。
 * 2 つ開けてしまうと、両方が同じ本物のエンダーチェストを書き戻し合って中身が混ざる。
 */
public final class EcSession {

    private final UUID uuid;
    private final EcRecord record;
    private final EcHolder holder;
    private final int unlockedRows;
    private Inventory inventory;

    /** 次 tick の書き戻しを予約済みか（クリックのたびにタスクを積まないため） */
    final AtomicBoolean syncQueued = new AtomicBoolean(false);
    /** DB へ書くべき変更があるか */
    final AtomicBoolean dirty = new AtomicBoolean(false);
    /** debounce タスクを予約済みか */
    final AtomicBoolean flushQueued = new AtomicBoolean(false);
    /** 閉じ処理を既に通したか（close と quit が二重に来ても 1 回にする） */
    final AtomicBoolean closed = new AtomicBoolean(false);

    EcSession(UUID uuid, EcRecord record, int unlockedRows) {
        this.uuid = uuid;
        this.record = record;
        this.unlockedRows = unlockedRows;
        this.holder = new EcHolder(this);
    }

    void attach(Inventory inventory) {
        this.inventory = inventory;
        this.holder.attach(inventory);
    }

    public UUID uuid() {
        return uuid;
    }

    public EcRecord record() {
        return record;
    }

    public EcHolder holder() {
        return holder;
    }

    public Inventory inventory() {
        return inventory;
    }

    public int unlockedRows() {
        return unlockedRows;
    }
}
