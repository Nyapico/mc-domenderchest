package domenderchest;

import domenderchest.unlock.UnlockCalculator;
import domenderchest.unlock.UnlockRule;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.logging.Logger;

/**
 * config.yml の読み取り。<b>資格情報の既定値は空文字</b>で、コードにも config にも実値を書かない。
 * 空のまま mysql を選んだ場合は接続を試みず、設定漏れとしてログに出す。
 */
public final class EcConfig {

    /** DB 接続 1 本ぶんの設定 */
    public static final class Db {
        public final String host;
        public final int port;
        public final String database;
        public final String username;
        public final String password;
        public final String url;

        private Db(ConfigurationSection sec) {
            this.host = sec == null ? "localhost" : sec.getString("host", "localhost");
            this.port = sec == null ? 3306 : sec.getInt("port", 3306);
            this.database = sec == null ? "" : sec.getString("database", "");
            this.username = sec == null ? "" : sec.getString("username", "");
            this.password = sec == null ? "" : sec.getString("password", "");

            boolean useSsl = sec != null && sec.getBoolean("useSSL", false);
            boolean allowPk = sec == null || sec.getBoolean("allowPublicKeyRetrieval", true);
            // JDBC は Java 側の名前しか受け付けない。utf8mb4 と書くと接続できない。
            String charset = sec == null ? "UTF-8" : sec.getString("characterEncoding", "UTF-8");
            if (charset == null || charset.isBlank() || charset.toLowerCase().startsWith("utf8mb4")) {
                charset = "UTF-8";
            }
            String tz = sec == null ? "Asia/Tokyo" : sec.getString("serverTimezone", "Asia/Tokyo");

            this.url = "jdbc:mysql://" + host + ":" + port + "/" + database
                    + "?useSSL=" + useSsl
                    + "&allowPublicKeyRetrieval=" + allowPk
                    + "&useUnicode=true"
                    + "&characterEncoding=" + charset
                    + "&serverTimezone=" + tz;
        }

        public boolean configured() {
            return !database.isBlank() && !username.isBlank();
        }
    }

    /** レベル 1 系統ぶんの引き先 */
    public static final class LevelTable {
        public final String table;
        public final String uuidColumn;
        public final String levelColumn;

        private LevelTable(ConfigurationSection sec, String table, String level, Logger log) {
            // 表名・カラム名は prepared statement に載らないので、ここで形を縛る。
            // 英数字と _ 以外が入っていたら既定値に落として警告する。
            this.table = sanitizeIdent(
                    sec == null ? table : sec.getString("table", table), table, log);
            this.uuidColumn = sanitizeIdent(
                    sec == null ? "uuid" : sec.getString("uuid-column", "uuid"), "uuid", log);
            this.levelColumn = sanitizeIdent(
                    sec == null ? level : sec.getString("level-column", level), level, log);
        }
    }

    public final String title;

    public final String storageType;
    public final Db storageDb;
    public final String storageTable;
    public final boolean storageStrict;

    public final String levelSource;
    public final Db levelDb;
    public final LevelTable mining;
    public final LevelTable fishing;
    public final LevelTable cooking;
    public final long levelCacheMillis;

    public final UnlockCalculator calculator;

    public final Material lockedMaterial;
    public final String lockedName;

    public final int joinDelayTicks;
    public final String discordWebhook;
    public final String serverName;

    public final int debounceTicks;
    public final int retry;
    public final int retrySeconds;

    /** 置いてあるエンダーチェストのブロックを右クリックしたとき、この GUI を開くか */
    public final boolean blockRedirect;
    /** これらのスコアボードタグを 1 つでも持っていたらブロック経由では開かせない（戦闘中など） */
    public final Set<String> blockDenyTags;
    public final String blockDenyMessage;

    public EcConfig(FileConfiguration cfg, Logger log) {
        this.title = color(cfg.getString("title", "&5エンダーチェスト"));

        this.storageType = cfg.getString("storage.type", "yaml").toLowerCase();
        this.storageDb = new Db(cfg.getConfigurationSection("storage.mysql"));
        String table = cfg.getString("storage.mysql.table", "dom_enderchest");
        this.storageTable = sanitizeIdent(table, "dom_enderchest", log);
        this.storageStrict = cfg.getBoolean("storage.mysql.strict", true);

        this.levelSource = cfg.getString("levels.source", "none").toLowerCase();
        this.levelDb = new Db(cfg.getConfigurationSection("levels.mysql"));
        this.mining = new LevelTable(cfg.getConfigurationSection("levels.tables.mining"),
                "player_ranks", "resource", log);
        this.fishing = new LevelTable(cfg.getConfigurationSection("levels.tables.fishing"),
                "player_ranks", "fishing_level", log);
        this.cooking = new LevelTable(cfg.getConfigurationSection("levels.tables.cooking"),
                "cooking_players", "level", log);
        this.levelCacheMillis = Math.max(0L, cfg.getLong("levels.cache-seconds", 60L)) * 1000L;

        this.calculator = readRules(cfg, log);

        Material mat = Material.matchMaterial(
                String.valueOf(cfg.getString("locked.material", "GRAY_STAINED_GLASS_PANE")));
        if (mat == null || !mat.isItem()) {
            log.warning("locked.material が不正。GRAY_STAINED_GLASS_PANE を使う");
            mat = Material.GRAY_STAINED_GLASS_PANE;
        }
        this.lockedMaterial = mat;
        this.lockedName = color(cfg.getString("locked.name", "&7未解放"));

        this.joinDelayTicks = Math.max(0, cfg.getInt("open.join-delay-ticks", 40));
        this.discordWebhook = cfg.getString("notify.discord-webhook", "").trim();
        this.serverName = cfg.getString("notify.server-name", "").trim();

        this.debounceTicks = Math.max(1, cfg.getInt("save.debounce-ticks", 20));
        this.retry = Math.max(0, cfg.getInt("save.retry", 3));
        this.retrySeconds = Math.max(5, cfg.getInt("save.retry-seconds", 30));

        this.blockRedirect = cfg.getBoolean("block.redirect", true);
        Set<String> tags = new LinkedHashSet<>();
        for (String t : cfg.getStringList("block.deny-tags")) {
            if (t != null && !t.isBlank()) {
                tags.add(t.trim());
            }
        }
        this.blockDenyTags = Collections.unmodifiableSet(tags);
        this.blockDenyMessage = color(cfg.getString("block.deny-message",
                "&c戦闘中はエンダーチェストを開けません。"));
        if (blockRedirect && blockDenyTags.isEmpty()) {
            // 気付かないうちに戦闘中の穴が開いていた、を防ぐための注意喚起。
            // 起動のたびに 1 行だけ出す（挙動は変えない）。
            log.info("block.redirect: true / block.deny-tags が空。"
                    + "戦闘中でもエンダーチェストのブロックからは開けます"
                    + "（combattag.sk はコマンド名でしか塞いでいないため）。");
        }
    }

    private static UnlockCalculator readRules(FileConfiguration cfg, Logger log) {
        ConfigurationSection sec = cfg.getConfigurationSection("unlock");
        if (sec == null) {
            log.warning("unlock セクションが無い。既定の条件表を使う");
            return UnlockCalculator.defaults();
        }
        List<UnlockRule> rules = new ArrayList<>();
        for (int row = UnlockCalculator.BASE_ROWS + 1; row <= UnlockCalculator.MAX_ROWS; row++) {
            ConfigurationSection rs = sec.getConfigurationSection(String.valueOf(row));
            if (rs == null) {
                log.warning("unlock." + row + " が無い。" + row + " 段目は解放不能として扱う");
                rules.add(new UnlockRule(row, 0, 0, 0));
                continue;
            }
            rules.add(new UnlockRule(row,
                    rs.getInt("mining", 0), rs.getInt("fishing", 0), rs.getInt("cooking", 0)));
        }
        return new UnlockCalculator(rules);
    }

    /** テーブル名・カラム名は識別子なので prepared statement に載らない。英数字と _ だけ通す */
    public static String sanitizeIdent(String raw, String fallback, Logger log) {
        if (raw == null || !raw.matches("[A-Za-z0-9_]{1,64}")) {
            log.warning("識別子 '" + raw + "' は使えない。" + fallback + " を使う");
            return fallback;
        }
        return raw;
    }

    private static String color(String s) {
        return s == null ? "" : s.replace('&', '§');
    }
}
