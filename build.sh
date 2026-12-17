#!/usr/bin/env bash
# DomEnderChest のビルド（javac 直叩き。opaudit/build.sh と同じ作り）
#
# 使い方:
#   bash build.sh
#   PAPER_SERVER=/opt/minecraft bash build.sh
#   PAPER_API=/path/to/purpur-api.jar bash build.sh
#
# 出力:
#   dist/DomEnderChest-<version>.jar   （version は plugin.yml から読む）
#
# 依存はサーバー API だけ。MySQL ドライバは同梱しない（DriverManager 任せ）。
#
# ★ この開発サーバーは Purpur。paper-api ではなく purpur-api を見ること。
#   adventure も api から露出しているので、libraries/ をまとめてクラスパスに入れる。
set -e

MODULE="domenderchest"
API_VERSION="1.21.8-R0.1-SNAPSHOT"
DEFAULT_SERVER="/opt/minecraft"

cd "$(dirname "$0")"
ROOT="$(pwd)"
SRC="$ROOT/$MODULE/src/main/java"
RES="$ROOT/$MODULE/src/main/resources"
OUT="$ROOT/$MODULE/out"
DIST="$ROOT/dist"

# --- JDK の解決（21 以上）---
if [ -n "$JAVA_HOME" ] && [ -x "$JAVA_HOME/bin/javac" ]; then
    JAVAC="$JAVA_HOME/bin/javac"; JARCMD="$JAVA_HOME/bin/jar"; JAVACMD="$JAVA_HOME/bin/java"
elif [ -x /usr/lib/jvm/java-21-openjdk-amd64/bin/javac ]; then
    JAVAC=/usr/lib/jvm/java-21-openjdk-amd64/bin/javac
    JARCMD=/usr/lib/jvm/java-21-openjdk-amd64/bin/jar
    JAVACMD=/usr/lib/jvm/java-21-openjdk-amd64/bin/java
elif command -v javac >/dev/null 2>&1; then
    JAVAC="javac"; JARCMD="jar"; JAVACMD="java"
else
    echo "ERROR: javac が見つからない。JDK 21 以上を入れるか JAVA_HOME を設定すること" >&2
    exit 1
fi

JAVAC_VER=$("$JAVAC" -version 2>&1 | grep -oE '[0-9]+' | head -1)
if [ -n "$JAVAC_VER" ] && [ "$JAVAC_VER" -lt 21 ]; then
    echo "ERROR: javac が Java $JAVAC_VER。21 以上が必要" >&2
    exit 1
fi

# --- サーバー API の解決 ---
CP=""
if [ -n "$PAPER_API" ]; then
    [ -f "$PAPER_API" ] || { echo "ERROR: PAPER_API のファイルが無い: $PAPER_API" >&2; exit 1; }
    CP="$PAPER_API"
    echo "== api: \$PAPER_API"
elif [ -n "$PAPER_SERVER" ] && [ -d "$PAPER_SERVER/libraries" ]; then
    CP=$(find "$PAPER_SERVER/libraries" -name '*.jar' | tr '\n' ':')
    echo "== api: \$PAPER_SERVER/libraries"
elif [ -d "$ROOT/libs" ] && [ -n "$(find "$ROOT/libs" -name '*.jar' 2>/dev/null)" ]; then
    CP=$(find "$ROOT/libs" -name '*.jar' | tr '\n' ':')
    echo "== api: ./libs"
elif [ -d "$DEFAULT_SERVER/libraries" ]; then
    CP=$(find "$DEFAULT_SERVER/libraries" -name '*.jar' | tr '\n' ':')
    echo "== api: $DEFAULT_SERVER/libraries"
else
    cat >&2 <<MSG
ERROR: サーバー API が見つからない。次のいずれかを用意すること:

  1) export PAPER_API=/path/to/purpur-api-$API_VERSION.jar
  2) export PAPER_SERVER=/path/to/server      # libraries/ を展開済みのサーバー
  3) mkdir libs && cp purpur-api-$API_VERSION.jar libs/
MSG
    exit 1
fi

# --- コンパイル ---
[ -d "$SRC" ] || { echo "ERROR: $SRC が無い" >&2; exit 1; }
rm -rf "$OUT"
mkdir -p "$OUT" "$DIST"

echo "== compile: $MODULE/src/main/java"
"$JAVAC" -encoding UTF-8 --release 21 -nowarn -cp "$CP" -d "$OUT" $(find "$SRC" -name '*.java')

# --- 解放判定の自己検査（Bukkit を使わないので単体で走る）---
echo "== selftest: domenderchest.unlock.UnlockSelfTest"
"$JAVACMD" -cp "$OUT" domenderchest.unlock.UnlockSelfTest

# --- 保存の単一飛行・救出ファイル判定の自己検査（1.2.2 の穴の回帰テスト。Bukkit 不要）---
echo "== selftest: domenderchest.gui.SaveQueueSelfTest"
"$JAVACMD" -cp "$OUT" domenderchest.gui.SaveQueueSelfTest

# --- resources を同梱 ---
cp -r "$RES/." "$OUT/"

# --- jar 化 ---
PLUGIN_YML="$RES/plugin.yml"
NAME=$(grep -E '^name:'    "$PLUGIN_YML" | head -1 | awk '{print $2}' | tr -d "'\"\r")
VER=$( grep -E '^version:' "$PLUGIN_YML" | head -1 | awk '{print $2}' | tr -d "'\"\r")
JARFILE="$DIST/$NAME-$VER.jar"

rm -f "$JARFILE"
"$JARCMD" cf "$JARFILE" -C "$OUT" .
echo "== built: $JARFILE"
echo "OK"
