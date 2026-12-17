package domenderchest.level;

import domenderchest.EcConfig;
import domenderchest.unlock.PlayerLevels;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 採掘 / 釣り / 料理のレベルを MySQL から引く。<b>SELECT しかしない。</b>
 * INSERT / UPDATE / DDL は 1 つも書いていない（他プラグインの表なので触らない）。
 *
 * <p>採掘と釣りは同じ表（player_ranks）、料理は別の表（cooking_players）。
 * この 2 表は uuid の照合順序が違うので <b>JOIN しない</b>。表ごとに別クエリで引く。
 * JOIN すると Illegal mix of collations になり、COLLATE の明示が要る。分ければその問題自体が無い。
 *
 * <p>uuid の書き方（ハイフンあり / なし）は表によって違うため、両方で照合する。
 */
public final class MySqlLevelSource implements LevelSource {

    private final EcConfig.Db db;
    private final EcConfig.LevelTable mining;
    private final EcConfig.LevelTable fishing;
    private final EcConfig.LevelTable cooking;
    private final Logger log;

    public MySqlLevelSource(EcConfig cfg, Logger log) {
        this.db = cfg.levelDb;
        this.mining = cfg.mining;
        this.fishing = cfg.fishing;
        this.cooking = cfg.cooking;
        this.log = log;
    }

    public void init() throws Exception {
        if (!db.configured()) {
            throw new IllegalStateException(
                    "levels.mysql の database / username が空。config.yml に接続先を設定すること");
        }
        try {
            Class.forName("com.mysql.cj.jdbc.Driver");
        } catch (ClassNotFoundException ignored) {
            // ServiceLoader 任せ
        }
        try (Connection conn = open()) {
            if (!conn.isValid(5)) {
                throw new SQLException("接続できたが無効");
            }
        }
    }

    @Override
    public PlayerLevels fetch(UUID uuid) {
        int m = PlayerLevels.UNKNOWN;
        int f = PlayerLevels.UNKNOWN;
        int c = PlayerLevels.UNKNOWN;
        try (Connection conn = open()) {
            if (mining.table.equals(fishing.table) && mining.uuidColumn.equals(fishing.uuidColumn)) {
                // 同じ表なら 1 回で両方引く
                int[] both = selectTwo(conn, mining, fishing.levelColumn, uuid);
                m = both[0];
                f = both[1];
            } else {
                m = selectOne(conn, mining, uuid);
                f = selectOne(conn, fishing, uuid);
            }
            c = selectOne(conn, cooking, uuid);
        } catch (SQLException e) {
            log.log(Level.WARNING, "レベルを引けなかった（段は増えないだけで、開いた段は閉じない）: " + uuid, e);
        }
        return new PlayerLevels(m, f, c);
    }

    private int selectOne(Connection conn, EcConfig.LevelTable t, UUID uuid) {
        String sql = "SELECT `" + t.levelColumn + "` FROM `" + t.table + "` "
                + "WHERE `" + t.uuidColumn + "` IN (?, ?) LIMIT 1";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            bindUuid(ps, uuid);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    int v = rs.getInt(1);
                    return rs.wasNull() ? PlayerLevels.UNKNOWN : v;
                }
            }
        } catch (SQLException e) {
            log.log(Level.WARNING, t.table + "." + t.levelColumn + " を引けなかった", e);
        }
        return PlayerLevels.UNKNOWN;
    }

    private int[] selectTwo(Connection conn, EcConfig.LevelTable t, String secondColumn, UUID uuid) {
        String sql = "SELECT `" + t.levelColumn + "`, `" + secondColumn + "` FROM `" + t.table + "` "
                + "WHERE `" + t.uuidColumn + "` IN (?, ?) LIMIT 1";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            bindUuid(ps, uuid);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    int a = rs.getInt(1);
                    boolean aNull = rs.wasNull();
                    int b = rs.getInt(2);
                    boolean bNull = rs.wasNull();
                    return new int[]{
                            aNull ? PlayerLevels.UNKNOWN : a,
                            bNull ? PlayerLevels.UNKNOWN : b};
                }
            }
        } catch (SQLException e) {
            log.log(Level.WARNING, t.table + " を引けなかった", e);
        }
        return new int[]{PlayerLevels.UNKNOWN, PlayerLevels.UNKNOWN};
    }

    private static void bindUuid(PreparedStatement ps, UUID uuid) throws SQLException {
        ps.setString(1, uuid.toString());
        ps.setString(2, uuid.toString().replace("-", ""));
    }

    private Connection open() throws SQLException {
        return DriverManager.getConnection(db.url, db.username, db.password);
    }

    @Override
    public void close() {
        // 毎回開いて閉じているので保持しているものは無い
    }

    @Override
    public String describe() {
        return "MySQL " + db.host + ":" + db.port + "/" + db.database
                + " （採掘=" + mining.table + "." + mining.levelColumn
                + " / 釣り=" + fishing.table + "." + fishing.levelColumn
                + " / 料理=" + cooking.table + "." + cooking.levelColumn + "、SELECT のみ）";
    }
}
