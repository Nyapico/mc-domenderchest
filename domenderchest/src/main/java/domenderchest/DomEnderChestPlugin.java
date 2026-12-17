package domenderchest;

import domenderchest.command.EcCommand;
import domenderchest.gui.EcListener;
import domenderchest.gui.EcManager;
import domenderchest.level.LevelSource;
import domenderchest.level.MySqlLevelSource;
import domenderchest.storage.EcStorage;
import domenderchest.storage.MySqlEcStorage;
import domenderchest.storage.YamlEcStorage;
import domenderchest.unlock.UnlockSelfTest;
import org.bukkit.Bukkit;
import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.util.List;
import java.util.logging.Level;

/**
 * エンダーチェストを 54 枠にする。
 *
 * <p>本物のエンダーチェストは <b>27 枠のまま</b>。サイズは絶対に変えない。
 * MySqlPlayerBridge が sync.enderChest: true で 27 枠を setContents しているので、
 * サイズを変えると MPB が落ちてプレイヤーが蹴られる。
 * 上 3 段は本物のミラーなので、既存の中身の移行作業はゼロ。
 */
public final class DomEnderChestPlugin extends JavaPlugin {

    private EcConfig config;
    private EcStorage storage;
    private LevelSource levelSource;
    private EcManager manager;
    /** 救出ファイルの読み書き。/ec restore が使う。 */
    private domenderchest.rescue.RescueStore rescueStore;
    private domenderchest.rescue.RescueAutoRestore autoRestore;
    private BukkitTask retryTask;

    @Override
    public void onEnable() {
        saveDefaultConfig();

        // 起動のたびに解放判定を自己検査する。ここが壊れていたら段の表示も判定も信用できない
        List<String> failures = UnlockSelfTest.run();
        if (failures.isEmpty()) {
            getLogger().info("解放判定の自己検査: 全項目 OK");
        } else {
            getLogger().severe("解放判定の自己検査: " + failures.size() + " 件 NG");
            failures.forEach(f -> getLogger().severe("  - " + f));
            getLogger().severe("判定が壊れているので無効化する。");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        if (!setup()) {
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        this.manager = new EcManager(this);
        getServer().getPluginManager().registerEvents(new EcListener(this, manager), this);
        this.rescueStore = new domenderchest.rescue.RescueStore(this);
        getServer().getPluginManager().registerEvents(
                new domenderchest.rescue.RescueListener(this, rescueStore), this);

        this.autoRestore = new domenderchest.rescue.RescueAutoRestore(this, rescueStore);
        getServer().getPluginManager().registerEvents(autoRestore, this);
        Bukkit.getOnlinePlayers().forEach(player -> manager.recordJoin(player.getUniqueId()));

        PluginCommand cmd = getCommand("ec");
        if (cmd == null) {
            getLogger().severe("/ec を登録できなかった。plugin.yml を確認すること。");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        EcCommand executor = new EcCommand(this);
        cmd.setExecutor(executor);
        cmd.setTabCompleter(executor);

        long period = 20L * config.retrySeconds;
        retryTask = Bukkit.getScheduler().runTaskTimerAsynchronously(
                this, () -> manager.retryPending(), period, period);

        warnRescueFiles();
        getLogger().info("有効化。保存先: " + storage.describe() + " / レベル: " + levelSource.describe());
    }

    @Override
    public void onDisable() {
        if (retryTask != null) {
            retryTask.cancel();
            retryTask = null;
        }
        if (manager != null) {
            // 開いている GUI を全部書き切ってから閉じる。ここを落とすと中身が消える
            manager.shutdown();
        }
        closeBackends();
        getLogger().info("無効化。");
    }

    /** /ec reload から。GUI が 1 つも開いていないときだけ呼ばれる */
    public void reloadEverything() {
        reloadConfig();
        closeBackends();
        if (!setup()) {
            getLogger().severe("読み直しに失敗。無効化する。");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        if (manager != null) {
            manager.clearFillerCache();
        }
    }

    private boolean setup() {
        this.config = new EcConfig(getConfig(), getLogger());

        // --- 保存先 ---
        if ("mysql".equals(config.storageType)) {
            MySqlEcStorage mysql = new MySqlEcStorage(config.storageDb, config.storageTable);
            try {
                mysql.init();
                this.storage = mysql;
            } catch (Exception e) {
                getLogger().log(Level.SEVERE, "MySQL に接続できなかった", e);
                mysql.close();
                if (config.storageStrict) {
                    getLogger().severe("storage.mysql.strict: true のため無効化する"
                            + "（黙って yaml に切り替えると保存先が 2 か所に分かれる）。");
                    return false;
                }
                getLogger().severe("yaml へフォールバックする。保存先が分かれることに注意。");
                this.storage = null;
            }
        }
        if (this.storage == null) {
            YamlEcStorage yaml = new YamlEcStorage(new File(getDataFolder(), "data"));
            try {
                yaml.init();
                this.storage = yaml;
            } catch (Exception e) {
                getLogger().log(Level.SEVERE, "保存先を用意できなかった", e);
                return false;
            }
        }

        // --- レベル ---
        if ("mysql".equals(config.levelSource)) {
            MySqlLevelSource src = new MySqlLevelSource(config, getLogger());
            try {
                src.init();
                this.levelSource = src;
            } catch (Exception e) {
                // レベルが引けなくても GUI は開ける（段が増えないだけ。開いた段は閉じない）
                getLogger().log(Level.SEVERE,
                        "レベル DB に接続できなかった。段の解放判定は止まるが、既に開いた段はそのまま", e);
                this.levelSource = new LevelSource.None();
            }
        } else {
            this.levelSource = new LevelSource.None();
        }
        return true;
    }

    private void closeBackends() {
        if (storage != null) {
            storage.close();
            storage = null;
        }
        if (levelSource != null) {
            levelSource.close();
            levelSource = null;
        }
    }

    private void warnRescueFiles() {
        File dir = new File(getDataFolder(), "rescue");
        File[] files = dir.listFiles((d, n) -> n.endsWith(".yml"));
        if (files != null && files.length > 0) {
            getLogger().severe("救出ファイルが " + files.length + " 件残っている: "
                    + dir.getAbsolutePath() + " … README の手順で中身を戻すこと。");
        }
    }

    public EcConfig config() {
        return config;
    }

    public EcStorage storage() {
        return storage;
    }

    public LevelSource levelSource() {
        return levelSource;
    }

    public EcManager manager() {
        return manager;
    }


    public domenderchest.rescue.RescueAutoRestore autoRestore() {
        return autoRestore;
    }

    public domenderchest.rescue.RescueStore rescueStore() {

        return rescueStore;

    }
}
