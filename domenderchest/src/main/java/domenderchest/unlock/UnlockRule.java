package domenderchest.unlock;

/**
 * 1 段ぶんの解放条件。3 つのうち <b>どれか 1 つ</b>（OR）を満たせば解放。
 *
 * 0 以下を入れた系統は「この段では条件にしない」ではなく「常に満たす」になってしまうため、
 * 無効化したい系統には {@link #DISABLED} を入れる。
 */
public final class UnlockRule {
    /** この系統では解放できない、という意味の閾値 */
    public static final int DISABLED = Integer.MAX_VALUE;

    private final int row;
    private final int mining;
    private final int fishing;
    private final int cooking;

    public UnlockRule(int row, int mining, int fishing, int cooking) {
        this.row = row;
        this.mining = normalize(mining);
        this.fishing = normalize(fishing);
        this.cooking = normalize(cooking);
    }

    private static int normalize(int threshold) {
        // 0 以下は「誰でも即解放」になってしまう。設定ミスを黙って通さず無効扱いにする。
        return threshold <= 0 ? DISABLED : threshold;
    }

    public int row() {
        return row;
    }

    public int mining() {
        return mining;
    }

    public int fishing() {
        return fishing;
    }

    public int cooking() {
        return cooking;
    }

    /** OR 判定。どれか 1 つでも閾値以上なら true */
    public boolean satisfiedBy(PlayerLevels levels) {
        return meets(levels.mining(), mining)
                || meets(levels.fishing(), fishing)
                || meets(levels.cooking(), cooking);
    }

    private static boolean meets(int level, int threshold) {
        if (threshold == DISABLED) {
            return false;
        }
        if (level == PlayerLevels.UNKNOWN) {
            return false;
        }
        return level >= threshold;
    }

    /** 未解放メッセージ用。「採掘25 / 釣り10 / 料理10 のどれか」 */
    public String describe() {
        StringBuilder sb = new StringBuilder();
        appendPart(sb, "採掘", mining);
        appendPart(sb, "釣り", fishing);
        appendPart(sb, "料理", cooking);
        if (sb.length() == 0) {
            return "解放条件なし";
        }
        return sb.toString();
    }

    private static void appendPart(StringBuilder sb, String label, int threshold) {
        if (threshold == DISABLED) {
            return;
        }
        if (sb.length() > 0) {
            sb.append(" / ");
        }
        sb.append(label).append(threshold);
    }
}
