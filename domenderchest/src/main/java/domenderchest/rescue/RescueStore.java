package domenderchest.rescue;

import domenderchest.DomEnderChestPlugin;
import domenderchest.storage.ItemCodec;
import domenderchest.unlock.UnlockCalculator;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

/**
 * 救出ファイルの読み書き。
 *
 * <p>救出ファイルは「下 3 段を DB に保存できなかったときの退避」で、
 * {@code plugins/DomEnderChest/rescue/&lt;uuid&gt;-&lt;時刻&gt;.yml} に落ちている。
 * 中身は uuid / unlocked-rows / rev / reason / saved-at / data(Base64) だけで、
 * <b>プレイヤー名が入っていない</b>。だから照合に手間がかかっていた。
 *
 * <p>参加時に DB と版が一致するファイルは自動復元する。
 * 競合した分は運営が GUI で照合し、必要なぶんだけ取り出す。取り出した残りは書き戻し、
 * 空になったファイルだけ {@code rescue/done/} へ移す（消さない）。
 */
public final class RescueStore {

    /**
     * 書き戻しの結果。<b>「残りあり」と「書けなかった」を必ず区別する。</b>
     *
     * <p>ここを 1 つの false にまとめていたせいで、書けなかった回も「書き戻しました」と
     * 表示していた。運営が取り出したぶんがファイルに残ったままになるので、
     * 次に開くと同じものがもう一度出る＝複製になる。
     */
    public enum WriteResult {
        /** 空になったので done/ へ移した。 */
        DONE,
        /** 残りをファイルへ書き戻した。 */
        KEPT,
        /** 書き戻せなかった。<b>ファイルの中身は取り出す前のまま。</b> */
        FAILED
    }

    /** 救出ファイル1件。 */
    public record Entry(Path path, UUID uuid, long savedAt, long rev, String reason,
                        int unlockedRows, ItemStack[] items, boolean autoRestorable) {

        /** 中身が1つでも入っているか。 */
        public boolean hasItems() {
            return !ItemCodec.isEmpty(items);
        }

        /** 入っている個数（表示用）。 */
        public int itemCount() {
            int total = 0;
            for (ItemStack item : items) {
                if (item != null && !item.getType().isAir()) {
                    total += item.getAmount();
                }
            }
            return total;
        }
    }

    private final DomEnderChestPlugin plugin;

    /** いま誰かが GUI で開いているファイル。二重に開かせると複製になる。 */
    private final Set<Path> open = ConcurrentHashMap.newKeySet();

    public RescueStore(DomEnderChestPlugin plugin) {
        this.plugin = plugin;
    }

    private File dir() {
        return new File(plugin.getDataFolder(), "rescue");
    }

    private File doneDir() {
        return new File(dir(), "done");
    }

    /** その人の救出ファイルを新しい順に。done/ は見ない。 */
    public List<Entry> find(UUID uuid) {
        File dir = dir();
        File[] files = dir.listFiles((d, name) ->
                name.startsWith(uuid + "-") && name.endsWith(".yml"));
        if (files == null) {
            return List.of();
        }
        List<Entry> found = new ArrayList<>();
        for (File file : files) {
            Entry entry = load(file.toPath());
            if (entry != null) {
                found.add(entry);
            }
        }
        found.sort(Comparator.comparingLong(Entry::savedAt).reversed());
        return found;
    }

    /** 残っている救出ファイルの総数（done/ を除く）。 */
    public int countOutstanding() {
        File[] files = dir().listFiles((d, name) -> name.endsWith(".yml"));
        return files == null ? 0 : files.length;
    }

    /** 自動復元用の候補。壊れたファイルも通知するため、Entry にせずパスを残す。 */
    public List<Path> oldestFirst(UUID uuid) {
        File[] files = dir().listFiles((d, name) ->
                name.startsWith(uuid + "-") && name.endsWith(".yml"));
        if (files == null) {
            if (dir().exists()) {
                plugin.getLogger().warning("救出ファイルの一覧を取得できなかった: " + uuid);
            }
            return List.of();
        }
        java.util.Map<Path, Long> times = new java.util.HashMap<>();
        for (File file : files) {
            long at = Long.MAX_VALUE;
            try {
                YamlConfiguration yml = new YamlConfiguration();
                yml.load(file);
                at = yml.getLong("saved-at", Long.MAX_VALUE);
            } catch (Exception ignored) {
                // 実処理で読み直して通知する。
            }
            times.put(file.toPath(), at);
        }
        List<Path> paths = new ArrayList<>(times.keySet());
        paths.sort(Comparator.<Path>comparingLong(times::get).thenComparing(Path::toString));
        return paths;
    }

    public Entry loadForAuto(Path path, UUID uuid) {
        Entry entry = load(path, true);
        if (entry != null && !entry.uuid().equals(uuid)) {
            plugin.getLogger().warning("救出ファイルの UUID がファイル名と異なる: " + path.getFileName());
            return null;
        }
        return entry;
    }

    /** 1件読む。壊れていたら null（ログには出す）。 */
    public Entry load(Path path) {
        return load(path, false);
    }

    private Entry load(Path path, boolean strict) {
        try {
            YamlConfiguration yml = new YamlConfiguration();
            yml.loadFromString(Files.readString(path, StandardCharsets.UTF_8));
            if (strict && ((!yml.isLong("rev") && !yml.isInt("rev"))
                    || yml.getLong("rev") < 0 || !yml.isInt("unlocked-rows")
                    || yml.getInt("unlocked-rows") < UnlockCalculator.BASE_ROWS
                    || yml.getInt("unlocked-rows") > UnlockCalculator.MAX_ROWS
                    || (!yml.isLong("saved-at") && !yml.isInt("saved-at")))) {
                plugin.getLogger().warning("自動復元に必要な情報が不正: " + path.getFileName());
                return null;
            }
            String rawUuid = yml.getString("uuid");
            if (rawUuid == null) {
                plugin.getLogger().warning("救出ファイルに uuid が無い: " + path);
                return null;
            }
            String data = yml.getString("data");
            ItemStack[] items = data == null
                    ? new ItemStack[UnlockCalculator.EXTRA_SLOTS]
                    : ItemCodec.decode(Base64.getDecoder().decode(data), UnlockCalculator.EXTRA_SLOTS);
            return new Entry(path, UUID.fromString(rawUuid),
                    yml.getLong("saved-at"), yml.getLong("rev"),
                    yml.getString("reason", "不明"),
                    yml.getInt("unlocked-rows", UnlockCalculator.MAX_ROWS), items,
                    yml.getBoolean("auto-restore", true));
        } catch (Exception e) {
            plugin.getLogger().log(Level.WARNING, "救出ファイルを読めなかった: " + path, e);
            return null;
        }
    }

    /**
     * GUI を閉じたときの書き戻し。
     *
     * <p>残りが空なら {@code done/} へ移す。<b>消さない。</b>
     * 空でなければ同じファイルに書き戻して、次に開いたときは残りだけが見える。
     *
     * @return done/ へ移したなら {@link WriteResult#DONE}、残りを書けたなら {@code KEPT}、
     *         書けなかったなら {@code FAILED}
     */
    public WriteResult writeBack(Entry entry, ItemStack[] remaining) {
        try {
            if (ItemCodec.isEmpty(remaining)) {
                File done = doneDir();
                if (!done.isDirectory() && !done.mkdirs()) {
                    plugin.getLogger().severe("done ディレクトリを作れない: " + done);
                    return WriteResult.FAILED;
                }
                Path to = done.toPath().resolve(entry.path().getFileName());
                Files.move(entry.path(), to, StandardCopyOption.REPLACE_EXISTING);
                plugin.getLogger().info("救出ファイルを渡し終えた（空になったので done へ）: " + to.getFileName());
                return WriteResult.DONE;
            }
            YamlConfiguration yml = new YamlConfiguration();
            // 手動返却で取り出した分を自動復元に混ぜない。
            yml.set("auto-restore", false);
            yml.set("uuid", entry.uuid().toString());
            yml.set("unlocked-rows", entry.unlockedRows());
            yml.set("rev", entry.rev());
            yml.set("reason", entry.reason());
            yml.set("saved-at", entry.savedAt());
            byte[] blob = ItemCodec.encode(remaining);
            yml.set("data", blob == null ? null : Base64.getEncoder().encodeToString(blob));
            // 直接上書きすると、途中で落ちたときにファイルが切り詰められて残り全部が消える。
            // 同じディレクトリに .tmp で書いてから置き換える（別 FS だと atomic にならないので同居必須）
            Path target = entry.path();
            Path parent = target.getParent();
            Path tmp = parent == null
                    ? Path.of(target.getFileName() + ".tmp")
                    : parent.resolve(target.getFileName() + ".tmp");
            Files.writeString(tmp, yml.saveToString(), StandardCharsets.UTF_8);
            try {
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                // atomic にできない環境（別 FS 等）。壊れる余地は残るが、書かないよりはよい
                plugin.getLogger().warning("ATOMIC_MOVE が使えないので通常の置き換えにする: " + target);
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
            plugin.getLogger().info("救出ファイルの残りを書き戻した: " + target.getFileName());
            return WriteResult.KEPT;
        } catch (Exception e) {
            // IOException だけでなく、YAML 化や encode で落ちた場合も「失敗」として返す。
            // 呼び側はここを掴めないと、取り出したぶんを二重に配ってしまう
            plugin.getLogger().log(Level.SEVERE, "救出ファイルを書き戻せなかった: " + entry.path(), e);
            return WriteResult.FAILED;
        }
    }

    /** 自動復元済みを done/ に保存する。既存の履歴は上書きしない。呼び側がファイルをロックする。 */
    public void archiveAuto(Entry entry) throws java.io.IOException {
        archive(entry, "-auto");
    }

    /** 停止時に詰まった保存が後から DB に届いていた分を done/ へ（返却不要）。 */
    public void archiveAlreadySaved(Entry entry) throws java.io.IOException {
        archive(entry, "-saved");
    }

    private void archive(Entry entry, String suffix) throws java.io.IOException {
        Path done = doneDir().toPath();
        Files.createDirectories(done);
        String name = entry.path().getFileName().toString();
        String stem = name.substring(0, name.length() - 4);
        Path target = done.resolve(stem + suffix + ".yml");
        for (int i = 1; Files.exists(target); i++) {
            target = done.resolve(stem + suffix + "-" + i + ".yml");
        }
        Files.move(entry.path(), target);
    }

    /** 二重に開かせない。自動復元と手動返却で共用。開けたら true。 */
    public boolean lock(Path path) {
        return open.add(path.toAbsolutePath().normalize());
    }

    public void unlock(Path path) {
        open.remove(path.toAbsolutePath().normalize());
    }
}
