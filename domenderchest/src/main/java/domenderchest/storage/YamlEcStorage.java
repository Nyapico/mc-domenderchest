package domenderchest.storage;

import domenderchest.unlock.UnlockCalculator;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Base64;
import java.util.UUID;

/**
 * 開発サーバー用。<b>本番の DB には一切触らない。</b>
 * plugins/DomEnderChest/data/&lt;uuid&gt;.yml に 1 人 1 ファイルで書く。
 *
 * 書き込みは一時ファイル → ATOMIC_MOVE。途中で落ちても半端なファイルが残らない。
 */
public final class YamlEcStorage implements EcStorage {

    private final File dir;

    public YamlEcStorage(File dir) {
        this.dir = dir;
    }

    @Override
    public void init() throws Exception {
        if (!dir.isDirectory() && !dir.mkdirs()) {
            throw new IOException("保存先ディレクトリを作れない: " + dir);
        }
    }

    @Override
    public EcRecord load(UUID uuid) throws Exception {
        File file = fileOf(uuid);
        if (!file.isFile()) {
            return EcRecord.empty(uuid);
        }
        YamlConfiguration yml = new YamlConfiguration();
        // 壊れた YAML は例外になる。握り潰さない（GUI を開かせないため）
        yml.load(file);
        int rows = yml.getInt("unlocked-rows", UnlockCalculator.BASE_ROWS);
        long rev = yml.getLong("rev", 0L);
        String b64 = yml.getString("data", null);
        byte[] blob = (b64 == null || b64.isBlank()) ? null : Base64.getDecoder().decode(b64);
        ItemStack[] extra = ItemCodec.decode(blob, UnlockCalculator.EXTRA_SLOTS);
        return new EcRecord(uuid, rows, extra, rev, false);
    }

    @Override
    public void save(EcRecord rec) throws Exception {
        File file = fileOf(rec.uuid());
        // 中身と版番号は同じ瞬間に写す
        EcRecord.Snapshot snap = rec.snapshot();
        long expected = snap.rev();
        if (file.isFile()) {
            YamlConfiguration current = new YamlConfiguration();
            current.load(file);
            long onDisk = current.getLong("rev", 0L);
            if (onDisk != expected) {
                throw new StaleWriteException(
                        "rev が食い違う（期待 " + expected + " / ファイル " + onDisk + "）: " + rec.uuid());
            }
        } else if (expected != 0L) {
            throw new StaleWriteException("ファイルが消えている: " + rec.uuid());
        }

        byte[] blob = ItemCodec.encode(snap.items());
        YamlConfiguration yml = new YamlConfiguration();
        yml.set("unlocked-rows", snap.unlockedRows());
        yml.set("rev", expected + 1L);
        yml.set("data", blob == null ? null : Base64.getEncoder().encodeToString(blob));
        yml.set("updated-at", System.currentTimeMillis());

        File tmp = new File(dir, rec.uuid() + ".yml.tmp");
        Files.writeString(tmp.toPath(), yml.saveToString(), StandardCharsets.UTF_8);
        Files.move(tmp.toPath(), file.toPath(),
                StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        rec.setRev(expected + 1L);
    }

    @Override
    public void close() {
        // 保持しているものは無い
    }

    @Override
    public String describe() {
        return "YAML " + dir.getAbsolutePath();
    }

    private File fileOf(UUID uuid) {
        return new File(dir, uuid + ".yml");
    }
}
