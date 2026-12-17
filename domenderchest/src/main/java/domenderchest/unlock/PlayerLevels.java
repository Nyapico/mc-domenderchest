package domenderchest.unlock;

/**
 * 解放判定に使う 3 系統のレベル。
 *
 * レベルを引けなかった系統は -1 を入れる。-1 は「条件を満たさない」であって 0 ではない。
 * 0 と -1 を分けているのは、DB 障害で全部 0 になったときに
 * 「レベル 0 なので解放なし」と「そもそも読めていない」を区別してログに出すため。
 * どちらにしてもラチェットなので、既に解放済みの段が閉じることはない。
 */
public final class PlayerLevels {
    public static final int UNKNOWN = -1;

    private final int mining;
    private final int fishing;
    private final int cooking;

    public PlayerLevels(int mining, int fishing, int cooking) {
        this.mining = mining;
        this.fishing = fishing;
        this.cooking = cooking;
    }

    public static PlayerLevels unknown() {
        return new PlayerLevels(UNKNOWN, UNKNOWN, UNKNOWN);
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

    public boolean allUnknown() {
        return mining == UNKNOWN && fishing == UNKNOWN && cooking == UNKNOWN;
    }

    @Override
    public String toString() {
        return "採掘=" + show(mining) + " 釣り=" + show(fishing) + " 料理=" + show(cooking);
    }

    private static String show(int v) {
        return v == UNKNOWN ? "不明" : Integer.toString(v);
    }
}
