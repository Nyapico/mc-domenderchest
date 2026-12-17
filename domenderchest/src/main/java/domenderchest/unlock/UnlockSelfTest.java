package domenderchest.unlock;

import java.util.ArrayList;
import java.util.List;

/**
 * 解放判定の自己検査。Bukkit を一切使わないので、ビルド直後に
 *   java -cp build/classes domenderchest.unlock.UnlockSelfTest
 * で単体実行できる。ゲーム内からは /ec selftest（OP 限定）でも同じ検査が走る。
 */
public final class UnlockSelfTest {

    public static List<String> run() {
        List<String> failures = new ArrayList<>();
        UnlockCalculator calc = UnlockCalculator.defaults();

        // --- 素のレベル → 段数 -------------------------------------------------
        check(failures, calc, "全部 0", 0, 0, 0, 3);
        check(failures, calc, "全部 未取得", -1, -1, -1, 3);
        check(failures, calc, "採掘 24（1 足りない）", 24, 0, 0, 3);
        check(failures, calc, "採掘 25 ちょうど", 25, 0, 0, 4);
        check(failures, calc, "釣り 10 だけ", 0, 10, 0, 4);
        check(failures, calc, "料理 10 だけ", 0, 0, 10, 4);
        check(failures, calc, "釣り 9（1 足りない）", 0, 9, 0, 3);
        check(failures, calc, "採掘 50", 50, 0, 0, 5);
        check(failures, calc, "釣り 25", 0, 25, 0, 5);
        check(failures, calc, "料理 25", 0, 0, 25, 5);
        check(failures, calc, "採掘 74", 74, 0, 0, 5);
        check(failures, calc, "採掘 75", 75, 0, 0, 6);
        check(failures, calc, "釣り 40", 0, 40, 0, 6);
        check(failures, calc, "料理 40", 0, 0, 40, 6);
        check(failures, calc, "上限超え（採掘 999）", 999, 999, 999, 6);

        // --- OR なので「別々の系統で条件を跨ぐ」ケース -------------------------
        // 採掘 25（4 段目 OK）＋ 釣り 25（5 段目 OK）→ 5 段
        check(failures, calc, "採掘25 + 釣り25", 25, 25, 0, 5);
        // 4 段目の条件はどれも未達なのに 5 段目の条件だけ満たす、はあり得ない
        // （5 段目の閾値は 4 段目より必ず厳しい）が、飛び級しないことを明示しておく
        check(failures, calc, "採掘50 のみ（4段目も採掘で満たす）", 50, 0, 0, 5);
        check(failures, calc, "料理40 + 採掘0 + 釣り0", 0, 0, 40, 6);

        // --- ラチェット：減る方向に動かないこと --------------------------------
        checkRatchet(failures, calc, "保存6段・レベル全0", 6, 0, 0, 0, 6);
        checkRatchet(failures, calc, "保存6段・DB読めず", 6, -1, -1, -1, 6);
        checkRatchet(failures, calc, "保存5段・レベルは6段相当", 5, 75, 0, 0, 6);
        checkRatchet(failures, calc, "保存3段・レベルは4段相当", 3, 25, 0, 0, 4);
        checkRatchet(failures, calc, "保存0段（壊れた値）", 0, 0, 0, 0, 3);
        checkRatchet(failures, calc, "保存99段（壊れた値）", 99, 0, 0, 0, 6);

        // --- 枠数とロック範囲 ---------------------------------------------------
        checkInt(failures, "slotsFor(3)", UnlockCalculator.slotsFor(3), 27);
        checkInt(failures, "slotsFor(4)", UnlockCalculator.slotsFor(4), 36);
        checkInt(failures, "slotsFor(5)", UnlockCalculator.slotsFor(5), 45);
        checkInt(failures, "slotsFor(6)", UnlockCalculator.slotsFor(6), 54);
        checkBool(failures, "3段: slot26 は開", UnlockCalculator.isLocked(26, 3), false);
        checkBool(failures, "3段: slot27 は錠", UnlockCalculator.isLocked(27, 3), true);
        checkBool(failures, "4段: slot35 は開", UnlockCalculator.isLocked(35, 4), false);
        checkBool(failures, "4段: slot36 は錠", UnlockCalculator.isLocked(36, 4), true);
        checkBool(failures, "5段: slot44 は開", UnlockCalculator.isLocked(44, 5), false);
        checkBool(failures, "5段: slot45 は錠", UnlockCalculator.isLocked(45, 5), true);
        checkBool(failures, "6段: slot53 は開", UnlockCalculator.isLocked(53, 6), false);
        // 54 以上はプレイヤーインベントリ側の raw slot。GUI のロック対象ではない
        checkBool(failures, "6段: slot54（下段）はロック対象外",
                UnlockCalculator.isLocked(54, 6), false);
        checkBool(failures, "3段: slot60（下段）はロック対象外",
                UnlockCalculator.isLocked(60, 3), false);

        // --- 設定ミスを黙って通さないこと --------------------------------------
        UnlockRule zero = new UnlockRule(4, 0, 0, 0);
        checkBool(failures, "閾値 0 は無効（誰でも解放にしない）",
                zero.satisfiedBy(new PlayerLevels(0, 0, 0)), false);
        UnlockRule miningOnly = new UnlockRule(4, 25, UnlockRule.DISABLED, UnlockRule.DISABLED);
        checkBool(failures, "DISABLED の系統では解放しない",
                miningOnly.satisfiedBy(new PlayerLevels(0, 999, 999)), false);
        checkBool(failures, "DISABLED でも生きている系統では解放する",
                miningOnly.satisfiedBy(new PlayerLevels(25, 0, 0)), true);

        // --- 段の順序を入れ替えて渡しても結果が同じこと ------------------------
        List<UnlockRule> shuffled = new ArrayList<>();
        shuffled.add(new UnlockRule(6, 75, 40, 40));
        shuffled.add(new UnlockRule(4, 25, 10, 10));
        shuffled.add(new UnlockRule(5, 50, 25, 25));
        UnlockCalculator reordered = new UnlockCalculator(shuffled);
        check(failures, reordered, "順序入替でも 採掘50 → 5段", 50, 0, 0, 5);

        return failures;
    }

    private static void check(List<String> failures, UnlockCalculator calc,
                              String name, int mining, int fishing, int cooking, int expected) {
        int actual = calc.rowsFromLevels(new PlayerLevels(mining, fishing, cooking));
        if (actual != expected) {
            failures.add(name + ": 期待 " + expected + " 段 / 実際 " + actual + " 段");
        }
    }

    private static void checkRatchet(List<String> failures, UnlockCalculator calc, String name,
                                     int stored, int mining, int fishing, int cooking, int expected) {
        int actual = calc.ratchet(stored, new PlayerLevels(mining, fishing, cooking));
        if (actual != expected) {
            failures.add(name + ": 期待 " + expected + " 段 / 実際 " + actual + " 段");
        }
    }

    private static void checkInt(List<String> failures, String name, int actual, int expected) {
        if (actual != expected) {
            failures.add(name + ": 期待 " + expected + " / 実際 " + actual);
        }
    }

    private static void checkBool(List<String> failures, String name, boolean actual, boolean expected) {
        if (actual != expected) {
            failures.add(name + ": 期待 " + expected + " / 実際 " + actual);
        }
    }

    public static void main(String[] args) {
        List<String> failures = run();
        if (failures.isEmpty()) {
            System.out.println("解放判定の自己検査: 全項目 OK");
            return;
        }
        System.out.println("解放判定の自己検査: " + failures.size() + " 件 NG");
        for (String f : failures) {
            System.out.println("  - " + f);
        }
        System.exit(1);
    }

    private UnlockSelfTest() {
    }
}
