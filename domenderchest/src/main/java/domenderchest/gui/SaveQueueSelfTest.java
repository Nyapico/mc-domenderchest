package domenderchest.gui;

import domenderchest.rescue.RescueFiles;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * 保存の単一飛行（{@link SaveQueue}）と救出ファイル判定（{@link RescueFiles}）の自己検査。
 * Bukkit を使わないので build.sh から単体で走る。1.2.1 の穴の回帰テストを兼ねる。
 */
public final class SaveQueueSelfTest {

    private SaveQueueSelfTest() {
    }

    public static void main(String[] args) throws Exception {
        List<String> failures = run();
        if (failures.isEmpty()) {
            System.out.println("SaveQueueSelfTest: 全項目 OK");
            return;
        }
        failures.forEach(f -> System.out.println("NG: " + f));
        System.exit(1);
    }

    public static List<String> run() throws Exception {
        List<String> ng = new ArrayList<>();
        ExecutorService pool = Executors.newCachedThreadPool();
        try {
            foldsToLatestScreen(pool, ng);
            busyWhileSaving(pool, ng);
            saverExceptionDoesNotStick(pool, ng);
            shutdownLeavesUnfinished(pool, ng);
            inlineWhenExecutorRejects(ng);
            saverErrorDoesNotStick(ng);
            takeQueuedBeforeSchedulerStarts(ng);
            takeQueuedExcludesRunning(pool, ng);
            autoRestoreRevision(ng);
            rescueFiles(ng);
        } finally {
            pool.shutdownNow();
        }
        return ng;
    }

    private static void check(List<String> ng, boolean ok, String what) {
        if (!ok) {
            ng.add(what);
        }
    }

    /** B: 保存中に別の画面から 2 回依頼 → 最新の画面の中身で 1 回だけ書き直す */
    private static void foldsToLatestScreen(ExecutorService pool, List<String> ng) throws Exception {
        UUID id = UUID.randomUUID();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        List<String> saved = Collections.synchronizedList(new ArrayList<>());
        SaveQueue<String> q = new SaveQueue<>(pool, (u, r) -> {
            if (r.equals("A")) {
                entered.countDown();
                await(release);
            }
            saved.add(r);
        }, (u, e) -> { });
        q.request(id, "A");
        check(ng, entered.await(2, TimeUnit.SECONDS), "B: 1 件目の保存が始まらない");
        q.request(id, "B1");
        q.request(id, "B2");
        release.countDown();
        check(ng, q.awaitIdle(2000), "B: 保存が終わらない");
        check(ng, saved.equals(List.of("A", "B2")),
                "B: 後の画面の最新の中身で 1 回だけ書き直すはず。実際: " + saved);
    }

    /** A: 保存が走っている間は busy（open が弾く根拠）。終われば外れる */
    private static void busyWhileSaving(ExecutorService pool, List<String> ng) throws Exception {
        UUID id = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        SaveQueue<String> q = new SaveQueue<>(pool, (u, r) -> {
            entered.countDown();
            await(release);
        }, (u, e) -> { });
        q.request(id, "close");
        check(ng, q.busy(id), "A: 依頼直後に busy でない");
        check(ng, entered.await(2, TimeUnit.SECONDS), "A: 保存が始まらない");
        check(ng, q.busy(id), "A: 保存中に busy でない（開き直せてしまう）");
        check(ng, !q.busy(other), "A: 別の人まで busy になっている");
        release.countDown();
        check(ng, q.awaitIdle(2000), "A: 保存が終わらない");
        check(ng, !q.busy(id), "A: 保存が終わっても busy のまま（開けなくなる）");
    }

    /** 保存が例外を投げても印が残らず、次の依頼が通る */
    private static void saverExceptionDoesNotStick(ExecutorService pool, List<String> ng) throws Exception {
        UUID id = UUID.randomUUID();
        List<String> saved = Collections.synchronizedList(new ArrayList<>());
        List<Throwable> errors = Collections.synchronizedList(new ArrayList<>());
        SaveQueue<String> q = new SaveQueue<>(pool, (u, r) -> {
            if (r.equals("boom")) {
                throw new IllegalStateException("test");
            }
            saved.add(r);
        }, (u, e) -> errors.add(e));
        q.request(id, "boom");
        check(ng, q.awaitIdle(2000), "例外: 終わらない");
        q.request(id, "ok");
        check(ng, q.awaitIdle(2000), "例外: 次が終わらない");
        check(ng, saved.equals(List.of("ok")) && errors.size() == 1,
                "例外: 次の依頼が通らない。saved=" + saved + " errors=" + errors.size());
    }

    /** E: 停止時、上限を過ぎても終わらない保存は unfinished に出る（救出へ回す）。close 後は新しく始めない */
    private static void shutdownLeavesUnfinished(ExecutorService pool, List<String> ng) throws Exception {
        UUID id = UUID.randomUUID();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        List<String> saved = Collections.synchronizedList(new ArrayList<>());
        SaveQueue<String> q = new SaveQueue<>(pool, (u, r) -> {
            entered.countDown();
            await(release);
            saved.add(r);
        }, (u, e) -> { });
        q.request(id, "running");
        check(ng, entered.await(2, TimeUnit.SECONDS), "E: 保存が始まらない");
        q.request(id, "queued");
        check(ng, !q.awaitIdle(100), "E: 走行中なのに idle と答えた");
        q.close();
        List<String> left = q.unfinished();
        check(ng, left.contains("running") && left.contains("queued"),
                "E: 終わらなかった依頼が unfinished に無い: " + left);
        release.countDown();
        q.awaitIdle(2000);
        check(ng, saved.equals(List.of("running")), "E: close 後に新しい保存を始めた: " + saved);
    }

    /** 非同期に出せない（無効化中）ときはその場で書く。印が残らない */
    private static void inlineWhenExecutorRejects(List<String> ng) {
        UUID id = UUID.randomUUID();
        List<String> saved = new ArrayList<>();
        SaveQueue<String> q = new SaveQueue<>(t -> {
            throw new IllegalStateException("disabled");
        }, (u, r) -> saved.add(r), (u, e) -> { });
        q.request(id, "x");
        check(ng, saved.equals(List.of("x")) && !q.busy(id), "拒否: その場で書かれない／印が残る");
    }

    /** RuntimeException 以外でも走者の印を残して後続保存を止めない。 */
    private static void saverErrorDoesNotStick(List<String> ng) {
        UUID id = UUID.randomUUID();
        List<String> saved = new ArrayList<>();
        SaveQueue<String> q = new SaveQueue<>(Runnable::run, (u, r) -> {
            if (r.equals("error")) {
                throw new AssertionError("test");
            }
            saved.add(r);
        }, (u, e) -> { });
        try {
            q.request(id, "error");
        } catch (AssertionError expected) {
            // 走者の印は finally で外れる必要がある。
        }
        q.request(id, "next");
        check(ng, saved.equals(List.of("next")) && !q.busy(id), "Error 後に保存の印が残った");
    }

    /** 停止中のスケジューラがタスクを起動しなくても、最新の未着手依頼を回収できる。 */
    private static void takeQueuedBeforeSchedulerStarts(List<String> ng) {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        List<Runnable> scheduled = new ArrayList<>();
        List<String> saved = new ArrayList<>();
        SaveQueue<String> q = new SaveQueue<>(scheduled::add, (u, r) -> saved.add(r), (u, e) -> { });
        q.request(a, "old");
        q.request(a, "latest");
        q.request(b, "other");
        q.close();
        List<String> taken = q.takeQueued();
        check(ng, taken.size() == 2 && taken.containsAll(List.of("latest", "other")),
                "takeQueued: 最新の未着手依頼だけを回収するはず: " + taken);
        check(ng, q.takeQueued().isEmpty() && q.unfinished().isEmpty() && q.idle(),
                "takeQueued: 回収済みなのに未解決／走者予約だけで待ち続ける");
        taken.forEach(saved::add); // 停止側で同期保存した後に、予約済みタスクが起動しても二重に書かない。
        scheduled.forEach(Runnable::run);
        check(ng, saved.size() == 2 && !q.busy(a) && q.busyCount() == 0,
                "takeQueued: 予約済み走者が回収した依頼をもう一度保存した");
    }

    private static void takeQueuedExcludesRunning(ExecutorService pool, List<String> ng) throws Exception {
        UUID id = UUID.randomUUID();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        List<String> saved = Collections.synchronizedList(new ArrayList<>());
        SaveQueue<String> q = new SaveQueue<>(pool, (u, r) -> {
            entered.countDown();
            await(release);
            saved.add(r);
        }, (u, e) -> { });
        q.request(id, "running");
        try {
            check(ng, entered.await(2, TimeUnit.SECONDS), "takeQueued: 走者が始まらない");
            q.request(id, "queued-old");
            q.request(id, "queued-latest");
            q.close();
            check(ng, q.takeQueued().equals(List.of("queued-latest")),
                    "takeQueued: 走行中まで回収した／最新依頼でない");
            check(ng, q.busy(id) && q.unfinished().equals(List.of("running")),
                    "takeQueued: 走行中の依頼が消えた");
        } finally {
            release.countDown();
        }
        check(ng, q.awaitIdle(2000) && saved.equals(List.of("running")),
                "takeQueued: 走行中の完了待ち／close 後の停止が壊れた");
    }

    private static void autoRestoreRevision(List<String> ng) {
        check(ng, RescueFiles.canAutoRestore(8L, 8L), "自動復元: 同じ版で復元できない");
        check(ng, RescueFiles.alreadySaved(10L, 11L, true), "保存済み判定: 遅れて届いた保存を見逃す");
        check(ng, !RescueFiles.alreadySaved(10L, 11L, false), "保存済み判定: 中身が違うのに保存済み扱い");
        check(ng, !RescueFiles.alreadySaved(10L, 12L, true), "保存済み判定: 2 版進んだのに保存済み扱い");
        check(ng, !RescueFiles.alreadySaved(10L, 10L, true), "保存済み判定: 同じ版を保存済み扱い");
        check(ng, RescueFiles.canAutoRestore(0L, 0L), "自動復元: 未作成行の版 0 を復元できない");
        check(ng, !RescueFiles.canAutoRestore(8L, 9L), "自動復元: DB が進んだのに復元できる");
        check(ng, !RescueFiles.canAutoRestore(9L, 8L), "自動復元: 救出版が進んでいても復元できる");
        check(ng, !RescueFiles.canAutoRestore(Long.MAX_VALUE, Long.MIN_VALUE),
                "自動復元: 大きな版の差を誤判定する");
    }

    /** C: 救出ファイルが残っている人だけ止める。done/ と .tmp は数えない */
    private static void rescueFiles(List<String> ng) throws Exception {
        File dir = Files.createTempDirectory("dec-rescue").toFile();
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        UUID c = UUID.randomUUID();
        try {
            check(ng, !RescueFiles.outstanding(new File(dir, "none"), a), "C: ディレクトリが無いのに止めた");
            Files.writeString(new File(dir, a + "-1760000000000.yml").toPath(), "uuid: x\n");
            new File(dir, "done").mkdirs();
            Files.writeString(new File(dir, "done/" + b + "-1.yml").toPath(), "uuid: x\n");
            Files.writeString(new File(dir, c + "-1.yml.tmp").toPath(), "uuid: x\n");
            check(ng, RescueFiles.outstanding(dir, a), "C: 救出ファイルがあるのに開ける");
            check(ng, !RescueFiles.outstanding(dir, b), "C: done/ 済みなのに止めた");
            check(ng, !RescueFiles.outstanding(dir, c), "C: .tmp だけなのに止めた");
        } finally {
            deleteTree(dir);
        }
    }

    private static void deleteTree(File f) {
        File[] kids = f.listFiles();
        if (kids != null) {
            for (File k : kids) {
                deleteTree(k);
            }
        }
        f.delete();
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
