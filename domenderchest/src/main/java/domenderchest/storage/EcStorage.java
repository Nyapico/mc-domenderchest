package domenderchest.storage;

import java.util.UUID;

/**
 * 下 3 段の保存先。<b>呼び出しは必ず非同期スレッドから</b>（退出時の同期保存を除く）。
 *
 * load / save は失敗したら必ず例外を投げること。黙って空を返してはいけない。
 * 空を返すと「中身が消えた GUI」を開いてしまい、閉じたときに空で上書きされる。
 */
public interface EcStorage {

    /** 接続とテーブル作成。失敗したら例外 */
    void init() throws Exception;

    /** 行が無ければ {@link EcRecord#empty(UUID)} を返す。読めなかったら例外 */
    EcRecord load(UUID uuid) throws Exception;

    /**
     * 保存。成功したら rec の rev を進める。
     * 版が食い違っていたら {@link StaleWriteException}（＝別のセッションが後から書いた）。
     */
    void save(EcRecord rec) throws Exception;

    void close();

    /** ログ表示用 */
    String describe();

    /** 楽観ロックの衝突。再試行しても直らないので、救出ファイルに落として人間に渡す */
    class StaleWriteException extends Exception {
        public StaleWriteException(String message) {
            super(message);
        }
    }
}
