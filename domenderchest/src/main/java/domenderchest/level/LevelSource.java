package domenderchest.level;

import domenderchest.unlock.PlayerLevels;

import java.util.UUID;

/**
 * 採掘 / 釣り / 料理のレベルを引く。<b>必ず非同期スレッドから呼ぶ。</b>
 *
 * 引けなかった系統は {@link PlayerLevels#UNKNOWN}。例外は投げない
 * （レベルが引けないことは GUI を開かない理由にならない。解放はラチェットなので
 * 引けなければ「今回は段が増えないだけ」で、既に開いた段は開いたまま）。
 */
public interface LevelSource {

    PlayerLevels fetch(UUID uuid);

    void close();

    String describe();

    /** レベルを引かない。解放段数は保存済みの値のまま */
    final class None implements LevelSource {
        @Override
        public PlayerLevels fetch(UUID uuid) {
            return PlayerLevels.unknown();
        }

        @Override
        public void close() {
        }

        @Override
        public String describe() {
            return "なし（保存済みの段数のみ）";
        }
    }
}
