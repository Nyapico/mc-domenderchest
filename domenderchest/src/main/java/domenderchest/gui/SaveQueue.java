package domenderchest.gui;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.HashMap;
import java.util.HashSet;
import java.util.concurrent.Executor;
import java.util.function.BiConsumer;

/**
 * 1 人ぶんの非同期保存を 1 本に絞る（単一飛行）。<b>Bukkit に触らない</b>（自己検査で単体で回すため）。
 *
 * <p>1.2.1 までは「やり直しの印」を UUID 単位の集合で持ち、走者は<b>最初に受け取った record</b>を
 * 握ったまま回っていた。保存中に開き直した別の画面から依頼が来ても、最初の画面の中身で
 * 書き直すだけになり、後の画面の変更が DB に残らなかった（巻き戻り）。
 *
 * <p>ここでは依頼そのもの（どの画面の record か）を UUID ごとに<b>最新の 1 件だけ</b>持つ。
 * 走っている保存が終わったら、最新の依頼の中身で 1 回だけ書き直す。何回来ても 1 回に畳む。
 *
 * @param <R> 依頼（record と、知らせる相手など）
 */
public final class SaveQueue<R> {

    /** 実際の保存。例外は投げてよい（ログに回して次へ進む）。 */
    public interface Saver<R> {
        void save(UUID id, R request);
    }

    private final Executor executor;
    private final Saver<R> saver;
    private final BiConsumer<UUID, Throwable> onError;

    /** まだ誰も拾っていない最新の依頼。 */
    private final Map<UUID, R> latest = new HashMap<>();
    /** いま保存している依頼。停止時に終わらなかったものを救出へ回すため。 */
    private final Map<UUID, R> running = new HashMap<>();
    /** 走者がいる UUID。 */
    private final Set<UUID> saving = new HashSet<>();

    private volatile boolean closed = false;

    public SaveQueue(Executor executor, Saver<R> saver, BiConsumer<UUID, Throwable> onError) {
        this.executor = executor;
        this.saver = saver;
        this.onError = onError;
    }

    /** 保存を頼む。走っていれば最新の依頼として畳む。 */
    public void request(UUID id, R request) {
        synchronized (this) {
            latest.put(id, request);
            if (closed || !saving.add(id)) {
                return;
            }
        }
        try {
            executor.execute(() -> drain(id));
        } catch (RuntimeException e) {
            // 非同期に出せない（無効化の途中など）。待たせず、この場で書く
            drain(id);
        }
    }

    private void drain(UUID id) {
        while (true) {
            R request;
            // 取り出しと running への登録を不可分にする。停止側に依頼が見えない隙間を作らない。
            synchronized (this) {
                if (closed || (request = latest.remove(id)) == null) {
                    saving.remove(id);
                    return;
                }
                running.put(id, request);
            }
            boolean completed = false;
            try {
                try {
                    saver.save(id, request);
                } catch (RuntimeException e) {
                    onError.accept(id, e);
                }
                completed = true;
            } finally {
                synchronized (this) {
                    running.remove(id);
                    if (!completed) {
                        // Error やエラーハンドラ自体の例外でも走者の印を残さない。
                        saving.remove(id);
                    }
                }
            }
        }
    }

    /** 未着手の依頼を全部引き取る。走行中の依頼は含めない。停止側は先に close() する。 */
    public synchronized List<R> takeQueued() {
        List<R> out = new ArrayList<>(latest.values());
        latest.clear();
        return out;
    }

    /** この人の保存が走っている、または待っている。 */
    public synchronized boolean busy(UUID id) {
        return running.containsKey(id) || latest.containsKey(id);
    }

    public synchronized boolean idle() {
        return running.isEmpty() && latest.isEmpty();
    }

    public synchronized int busyCount() {
        Set<UUID> ids = new HashSet<>();
        ids.addAll(running.keySet());
        ids.addAll(latest.keySet());
        return ids.size();
    }

    /**
     * 全部終わるまで待つ。上限を過ぎたら false。
     *
     * @param timeoutMillis 待つ上限
     */
    public boolean awaitIdle(long timeoutMillis) {
        long deadline = System.currentTimeMillis() + Math.max(0L, timeoutMillis);
        while (!idle()) {
            if (System.currentTimeMillis() >= deadline) {
                return false;
            }
            try {
                Thread.sleep(20L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return idle();
            }
        }
        return true;
    }

    /** これ以降は新しく保存を始めない（停止用）。走っている 1 件は止めない。 */
    public synchronized void close() {
        closed = true;
    }

    /** 終わっていない依頼（走行中＋未着手）。同じ依頼は 1 回だけ。停止時に救出へ回す。 */
    public synchronized List<R> unfinished() {
        Map<R, Boolean> seen = new IdentityHashMap<>();
        List<R> out = new ArrayList<>();
        for (R r : running.values()) {
            if (seen.put(r, Boolean.TRUE) == null) {
                out.add(r);
            }
        }
        for (R r : latest.values()) {
            if (seen.put(r, Boolean.TRUE) == null) {
                out.add(r);
            }
        }
        return out;
    }
}
