package domenderchest.unlock;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * レベル → 解放段数。<b>Bukkit に一切依存しない</b>ので単体で自己検査できる。
 *
 * 仕様（承認済み）
 * <ul>
 *   <li>3 段（27 枠）は無条件。本物のエンダーチェストのミラーなので閉じることはない</li>
 *   <li>4/5/6 段目はそれぞれ OR 条件。上の段だけ先に満たしても、下の段が未達なら開かない
 *       （飛び級させない。4 段目が閉じたまま 5 段目が開くと表示も判定も破綻するため）</li>
 *   <li>ラチェット：保存済みの段数より小さい結果を返さない</li>
 * </ul>
 */
public final class UnlockCalculator {
    /** 本物のエンダーチェストと同じ 3 段。ここは常に開いている */
    public static final int BASE_ROWS = 3;
    public static final int MAX_ROWS = 6;
    public static final int SLOTS_PER_ROW = 9;
    /** 上 3 段＝本物のミラー範囲（raw slot 0..26） */
    public static final int MIRROR_SLOTS = BASE_ROWS * SLOTS_PER_ROW;
    /** 下 3 段＝独自保存の枠数（raw slot 27..53） */
    public static final int EXTRA_SLOTS = (MAX_ROWS - BASE_ROWS) * SLOTS_PER_ROW;

    private final List<UnlockRule> rules = new ArrayList<>();

    /** 段番号の小さい順に並べ替えて保持する。設定ファイルの並び順に依存させない */
    public UnlockCalculator(List<UnlockRule> rules) {
        List<UnlockRule> copy = new ArrayList<>(rules);
        copy.sort(Comparator.comparingInt(UnlockRule::row));
        for (UnlockRule rule : copy) {
            if (rule.row() > BASE_ROWS && rule.row() <= MAX_ROWS) {
                this.rules.add(rule);
            }
        }
    }

    /** 既定（承認済みの表そのもの） */
    public static UnlockCalculator defaults() {
        List<UnlockRule> list = new ArrayList<>();
        list.add(new UnlockRule(4, 25, 10, 10));
        list.add(new UnlockRule(5, 50, 25, 25));
        list.add(new UnlockRule(6, 75, 40, 40));
        return new UnlockCalculator(list);
    }

    public List<UnlockRule> rules() {
        return List.copyOf(rules);
    }

    /** 段 row の条件。無ければ null */
    public UnlockRule ruleFor(int row) {
        for (UnlockRule rule : rules) {
            if (rule.row() == row) {
                return rule;
            }
        }
        return null;
    }

    /** レベルだけから求まる段数（ラチェットを考慮しない生の値） */
    public int rowsFromLevels(PlayerLevels levels) {
        int rows = BASE_ROWS;
        for (UnlockRule rule : rules) {
            // 下の段から順に見て、満たさない段が出たらそこで打ち切る（飛び級させない）
            if (rule.row() != rows + 1) {
                continue;
            }
            if (!rule.satisfiedBy(levels)) {
                break;
            }
            rows = rule.row();
        }
        return clamp(rows);
    }

    /**
     * ラチェット適用後の段数。<b>減る方向には絶対に動かない。</b>
     * レベルが下がっても、条件表を厳しくしても、DB が読めなくても、既に開いた段は開いたまま。
     * これが「アイテム消失事故が構造的に起きない」の実体。
     */
    public int ratchet(int storedRows, PlayerLevels levels) {
        return Math.max(clamp(storedRows), rowsFromLevels(levels));
    }

    public static int clamp(int rows) {
        if (rows < BASE_ROWS) {
            return BASE_ROWS;
        }
        return Math.min(rows, MAX_ROWS);
    }

    public static int slotsFor(int rows) {
        return clamp(rows) * SLOTS_PER_ROW;
    }

    /** raw slot が未解放かどうか。GUI は常に 54 枠で開くので、ここで弾く */
    public static boolean isLocked(int rawSlot, int unlockedRows) {
        return rawSlot >= 0 && rawSlot < MAX_ROWS * SLOTS_PER_ROW && rawSlot >= slotsFor(unlockedRows);
    }
}
