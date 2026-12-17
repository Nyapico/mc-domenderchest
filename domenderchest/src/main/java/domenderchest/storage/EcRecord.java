package domenderchest.storage;

import domenderchest.unlock.UnlockCalculator;
import org.bukkit.inventory.ItemStack;

import java.util.UUID;

/**
 * DB 1 行ぶん。下 3 段（27 枠）の中身と、解放済み段数と、楽観ロック用の版番号。
 *
 * rev は「この行を何回書いたか」。保存時に {@code WHERE rev = <読んだときの rev>} を付ける。
 * 3 台が同じ DB を見ているので、サーバー移動直後などに古いスナップショットで
 * 上書きしてしまう事故をここで止める。
 */
public final class EcRecord {
    private final UUID uuid;
    private int unlockedRows;
    private ItemStack[] extra;
    private long rev;
    /** DB にまだ行が無い（新規プレイヤー） */
    private final boolean fresh;

    public EcRecord(UUID uuid, int unlockedRows, ItemStack[] extra, long rev, boolean fresh) {
        this.uuid = uuid;
        this.unlockedRows = UnlockCalculator.clamp(unlockedRows);
        this.extra = normalize(extra);
        this.rev = rev;
        this.fresh = fresh;
    }

    public static EcRecord empty(UUID uuid) {
        return new EcRecord(uuid, UnlockCalculator.BASE_ROWS,
                new ItemStack[UnlockCalculator.EXTRA_SLOTS], 0L, true);
    }

    private static ItemStack[] normalize(ItemStack[] in) {
        ItemStack[] out = new ItemStack[UnlockCalculator.EXTRA_SLOTS];
        if (in != null) {
            System.arraycopy(in, 0, out, 0, Math.min(in.length, out.length));
        }
        return out;
    }

    public UUID uuid() {
        return uuid;
    }

    public synchronized int unlockedRows() {
        return unlockedRows;
    }

    /** ラチェット。減る方向には書き換えられない */
    public synchronized void raiseUnlockedRows(int rows) {
        int next = UnlockCalculator.clamp(rows);
        if (next > unlockedRows) {
            unlockedRows = next;
        }
    }

    /**
     * 生の配列。<b>メインスレッドからのみ触ること。</b>
     * 非同期の保存側は {@link #extraCopy()} を使う。
     */
    public ItemStack[] extra() {
        return extra;
    }

    /**
     * 保存用のスナップショット。GUI 側の書き戻し（{@code synchronized (record)}）と
     * 排他するので、保存の途中で配列が書き換わって「片方の枠にも新しい枠にも同じ物がある」
     * 中途半端なスナップショットを焼き付けることがない。
     */
    public synchronized ItemStack[] extraCopy() {
        ItemStack[] out = new ItemStack[extra.length];
        for (int i = 0; i < extra.length; i++) {
            out[i] = extra[i] == null ? null : extra[i].clone();
        }
        return out;
    }

    public void setExtra(ItemStack[] items) {
        this.extra = normalize(items);
    }

    public synchronized long rev() {
        return rev;
    }

    public synchronized void setRev(long rev) {
        this.rev = rev;
    }

    /**
     * 保存用。中身・段数・版番号を<b>同じ瞬間に</b>写す（1.2.2）。
     *
     * <p>1.2.1 までは中身を写したあとで版番号を別に読んでいたので、間に別の保存が版を上げると
     * 古い中身が新しい版番号で通る（巻き戻り）余地があった。
     */
    public synchronized Snapshot snapshot() {
        return new Snapshot(extraCopy(), unlockedRows, rev);
    }

    /** 保存の 1 回ぶん。items は複製済み */
    public record Snapshot(ItemStack[] items, int unlockedRows, long rev) {
    }

    public boolean fresh() {
        return fresh;
    }
}
