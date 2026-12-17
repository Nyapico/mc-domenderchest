package domenderchest.rescue;

import java.io.File;
import java.util.UUID;

/** 救出ファイルの列挙と、自動復元の版照合。Bukkit に依存しない。 */
public final class RescueFiles {

    private RescueFiles() {
    }

    /** 同じ版を読んだ後に失敗した保存だけを自動復元する。 */
    public static boolean canAutoRestore(long fileRev, long dbRev) {
        return fileRev == dbRev;
    }

    /**
     * 停止時に時間切れで救出へ回した保存が、プラグイン終了後に DB 側で完了していた形。
     * DB がファイルの版のちょうど次で、中身も同じなら返却不要（返すと二重になる）。
     */
    public static boolean alreadySaved(long fileRev, long dbRev, boolean sameItems) {
        return dbRev == fileRev + 1 && sameItems;
    }

    /**
     * {@code dir} 直下に {@code <uuid>-*.yml} が 1 つでもあるか。{@code done/} の中は見ない。
     *
     * <p>ディレクトリがあるのに一覧を取れないときは<b>「ある」</b>とみなす（開かせない側に倒す）。
     */
    public static boolean outstanding(File dir, UUID uuid) {
        if (!dir.exists()) {
            return false;
        }
        String[] names = dir.list();
        if (names == null) {
            return true;
        }
        String prefix = uuid + "-";
        for (String name : names) {
            if (name.startsWith(prefix) && name.endsWith(".yml")) {
                return true;
            }
        }
        return false;
    }
}
