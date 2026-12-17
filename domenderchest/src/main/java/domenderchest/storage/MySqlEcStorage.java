package domenderchest.storage;

import domenderchest.EcConfig;
import domenderchest.unlock.UnlockCalculator;
import org.bukkit.inventory.ItemStack;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.UUID;

/**
 * 下 3 段を MySQL に保存する。
 *
 * <p>テーブルは起動時に CREATE TABLE IF NOT EXISTS で作る。<b>既存のテーブルには触らない</b>
 * （ALTER も DROP も無い）。
 *
 * <p>書き込みは楽観ロック。読んだときの rev を WHERE に付けるので、同じ UUID が
 * 2 か所で開かれていても、古いスナップショットで新しい中身を潰すことはない。
 * unlocked_rows は SQL 側でも GREATEST を通しているので、DB に直接触られても段は減らない。
 */
public final class MySqlEcStorage implements EcStorage {

    private static final int MAX_POOL = 4;

    private final EcConfig.Db db;
    private final String table;
    private final Deque<Connection> pool = new ArrayDeque<>();
    private volatile boolean closed = false;

    public MySqlEcStorage(EcConfig.Db db, String table) {
        this.db = db;
        this.table = table;
    }

    @Override
    public void init() throws Exception {
        if (!db.configured()) {
            throw new IllegalStateException(
                    "storage.mysql の database / username が空。config.yml に接続先を設定すること");
        }
        try {
            Class.forName("com.mysql.cj.jdbc.Driver");
        } catch (ClassNotFoundException ignored) {
            // ServiceLoader で見つかることが多いので続行する
        }
        Connection conn = borrow();
        try (Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE IF NOT EXISTS `" + table + "` ("
                    + "uuid VARCHAR(36) NOT NULL PRIMARY KEY, "
                    + "unlocked_rows INT NOT NULL DEFAULT " + UnlockCalculator.BASE_ROWS + ", "
                    + "data LONGBLOB NULL, "
                    + "rev BIGINT NOT NULL DEFAULT 0, "
                    + "updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP "
                    + "ON UPDATE CURRENT_TIMESTAMP"
                    + ") DEFAULT CHARSET=utf8mb4");
        } finally {
            giveBack(conn);
        }
    }

    @Override
    public EcRecord load(UUID uuid) throws Exception {
        Connection conn = borrow();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT unlocked_rows, data, rev FROM `" + table + "` WHERE uuid = ?")) {
            ps.setString(1, uuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return EcRecord.empty(uuid);
                }
                int rows = rs.getInt("unlocked_rows");
                byte[] blob = rs.getBytes("data");
                long rev = rs.getLong("rev");
                // decode が投げたらそのまま上へ。GUI を開かせないのが正しい
                ItemStack[] extra = ItemCodec.decode(blob, UnlockCalculator.EXTRA_SLOTS);
                return new EcRecord(uuid, rows, extra, rev, false);
            }
        } finally {
            giveBack(conn);
        }
    }

    @Override
    public void save(EcRecord rec) throws Exception {
        // 中身と版番号は同じ瞬間に写す（間に版が上がって古い中身が新しい版で通らないように）
        EcRecord.Snapshot snap = rec.snapshot();
        byte[] blob = ItemCodec.encode(snap.items());
        Connection conn = borrow();
        try {
            if (snap.rev() == 0L) {
                // 新規行。同時に 2 か所から入れたら重複キーで落ちる＝衝突として扱う
                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO `" + table + "` (uuid, unlocked_rows, data, rev) "
                                + "VALUES (?, ?, ?, 1)")) {
                    ps.setString(1, rec.uuid().toString());
                    ps.setInt(2, snap.unlockedRows());
                    ps.setBytes(3, blob);
                    ps.executeUpdate();
                    rec.setRev(1L);
                    return;
                } catch (SQLException e) {
                    if (isDuplicate(e)) {
                        throw new StaleWriteException(
                                "新規行を入れようとしたが既に行がある: " + rec.uuid());
                    }
                    throw e;
                }
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE `" + table + "` SET "
                            + "unlocked_rows = GREATEST(unlocked_rows, ?), data = ?, rev = rev + 1 "
                            + "WHERE uuid = ? AND rev = ?")) {
                ps.setInt(1, snap.unlockedRows());
                ps.setBytes(2, blob);
                ps.setString(3, rec.uuid().toString());
                ps.setLong(4, snap.rev());
                int n = ps.executeUpdate();
                if (n == 0) {
                    throw new StaleWriteException(
                            "rev=" + snap.rev() + " で更新できなかった（他から書かれている）: " + rec.uuid());
                }
                rec.setRev(snap.rev() + 1L);
            }
        } finally {
            giveBack(conn);
        }
    }

    private static boolean isDuplicate(SQLException e) {
        return e.getErrorCode() == 1062 || "23000".equals(e.getSQLState());
    }

    @Override
    public void close() {
        closed = true;
        synchronized (pool) {
            while (!pool.isEmpty()) {
                try {
                    pool.pop().close();
                } catch (SQLException ignored) {
                    // 閉じられないものは諦める
                }
            }
        }
    }

    @Override
    public String describe() {
        return "MySQL " + db.host + ":" + db.port + "/" + db.database + " table=" + table;
    }

    private Connection borrow() throws SQLException {
        if (closed) {
            throw new SQLException("保存先は既に閉じている");
        }
        Connection conn;
        synchronized (pool) {
            conn = pool.poll();
        }
        if (conn != null) {
            try {
                if (conn.isValid(2)) {
                    return conn;
                }
                conn.close();
            } catch (SQLException ignored) {
                // 検証できないものは捨てて開き直す
            }
        }
        return DriverManager.getConnection(db.url, db.username, db.password);
    }

    private void giveBack(Connection conn) {
        if (conn == null) {
            return;
        }
        synchronized (pool) {
            if (!closed && pool.size() < MAX_POOL) {
                pool.push(conn);
                return;
            }
        }
        try {
            conn.close();
        } catch (SQLException ignored) {
            // 捨てるだけ
        }
    }
}
