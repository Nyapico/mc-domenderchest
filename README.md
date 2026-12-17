# DomEnderChest

エンダーチェストを **54 枠（9x6）** にするプラグイン。Paper / Purpur 1.21.8、Java 21。

```
raw slot  0 .. 26   本物のエンダーチェストのミラー（本物は 27 枠のまま）
raw slot 27 .. 53   このプラグインの保存先（下 3 段）
```

上 3 段が本物のミラーなので、**既存の中身の移行作業はゼロ**。入れ替えた瞬間から
いままでの中身がそのまま 1〜3 段目に見える。

## 何をするか

- `/ec` を独自の 54 枠 GUI に差し替える（`/enderchest` `/echest` も同じ）
- **置いてあるエンダーチェストのブロックを右クリックしたときも同じ 54 枠 GUI を開く**（1.1.0〜）。
  コマンドとブロックで枠数が食い違わない。→ 詳細は下の「ブロックから開く（1.1.0〜）」
- 4〜6 段目は解放条件を満たすまで灰色の板ガラスで塞ぐ。クリックは弾く
- 解放は **ラチェット式**。一度開いた段は、レベルが下がっても条件表を厳しくしても
  **二度と閉じない**。段が閉じないので、閉じた段にアイテムが取り残されて消える事故が
  構造的に起きない

### 解放条件（どれか 1 つ＝OR）

| 段 | 枠 | 条件 |
|---|---|---|
| 4 段目 | 36 | 採掘 25 **or** 釣り 10 **or** 料理 10 |
| 5 段目 | 45 | 採掘 50 **or** 釣り 25 **or** 料理 25 |
| 6 段目 | 54 | 採掘 75 **or** 釣り 40 **or** 料理 40 |

レベルの在りか（**SELECT しかしない**）:
採掘 = `player_ranks.resource` / 釣り = `player_ranks.fishing_level` / 料理 = `cooking_players.level`。
この 2 表は `uuid` の照合順序が違うので **JOIN しない**。表ごとに別クエリで引いている。

## ★ 本物のエンダーチェストのサイズは絶対に変えない

MySqlPlayerBridge が 3 台とも `sync.enderChest: true` で **27 枠を `setContents`** している。
本物を 54 枠にすると MPB がそこで落ち、プレイヤーが蹴られる。
このプラグインは本物に一切サイズ変更を加えず、**ミラー + 書き戻し**で 54 枠に見せている。

## 事故対策

| 起きた事故 | 対策 |
|---|---|
| タイトル一致で判定して複製できた | `InventoryHolder`（`EcHolder`）で判定。**タイトルは一切見ない**。さらにホルダーが指すセッションが「いま登録されているセッションそのもの（`==`）」であることまで確認する |
| GUI を 2 つ開かれて中身が混ざった | 1 人 1 セッション。既に開いていれば**同じ GUI を開き直す**。読み込み中フラグで `/ec` 連打も 1 回にまとめる |
| 死亡時に倍増できた（drop が closeContainer より先） | クリック / ドラッグのたびに**次 tick で本物へ書き戻す**。さらに `PlayerDeathEvent` を `LOWEST`（ドロップ計算より前）で受けて同期保存＋強制クローズ |
| GUI を開いたままサーバー移動 / クラッシュ | 上と同じ write-through。取りこぼしは最大 1 tick。`PlayerQuitEvent` は `LOWEST`（**MPB より先**）で同期保存＋強制クローズ。`onDisable` でも全員ぶん書き切る |
| 書き戻しに失敗して本物の中身が消える | 上 3 段の書き戻しは**メモリ上の `setItem` だけ**なので失敗しようがない。下 3 段の DB 保存が失敗したら再試行 → 打ち切ったら `plugins/DomEnderChest/rescue/` に中身を書き出し、**解決するまでその人の GUI を開かせない**（古いスナップショットで開いて上書き＝消失、を止める） |
| 読み込み失敗で空の GUI を開き、閉じて空で上書き | 読めなかったら**開かない**。`ItemCodec.decode` は失敗時に例外を投げる（空配列を返さない） |
| 板ガラスの持ち出し・混入 | 板ガラスには PersistentDataContainer の印が付く。掴む・押し込む・ホットバー入替・ドラッグを全部弾く。印が違うので普通のガラスと `isSimilar` にならず、シフトクリックで重なることもない |
| 未解放枠への部分的なドラッグ | 1 枠でも未解放に掛かったら**ドラッグ全体**を止める |
| 同じ UUID を 2 か所から書く | 行に `rev` を持たせた楽観ロック。`WHERE rev = <読んだときの値>`。`unlocked_rows` は SQL 側でも `GREATEST` を通すので段は減らない |

## ブロックから開く（1.1.0〜）

1.0.0 では `/ec` が 54 枠、ブロックの右クリックがバニラの 27 枠、と食い違っていた。
1.1.0 でブロック側も 54 枠 GUI に揃えた。

### どう捕まえているか

`EcListener#onInteract`（`PlayerInteractEvent`）1 か所だけ。

| 条件 | 扱い |
|---|---|
| `Action.RIGHT_CLICK_BLOCK` 以外 | 素通り |
| `getHand() != EquipmentSlot.HAND` | 素通り。**右クリック 1 回でメイン / オフの 2 回飛んでくる**ので片方だけ見る |
| クリックしたブロックが `ENDER_CHEST` 以外 | 素通り |
| `block.redirect: false` | 素通り（＝ 1.0.0 と同じ挙動に戻る） |
| シフト中 **かつ** 手に何か持っている | 素通り。**ブロックの設置を邪魔しない**（バニラも同じ条件で開かない。手ぶらのシフト右クリックは開く） |
| `domenderchest.use` を持っていない | 素通り。何も奪わずバニラの 27 枠のまま |
| `block.deny-tags` のタグを持っている | **キャンセルして開かない**（27 枠も開かせない）。`block.deny-message` を出す |
| 上のどれでもない | `setCancelled(true)` して `EcManager#open(player)` |

### 二重管理にしていない

開く処理は **`/ec` と同じ `EcManager#open(Player)` をそのまま呼ぶだけ**。
セッション（1 人 1 つ）・書き戻し・debounce 保存・救出ファイル・ラチェット・
読み込み中フラグは全部 `EcManager` が握ったままで、**ブロック用の経路は 1 行も足していない**。

- 既に GUI を開いていれば `open()` が同じ `Inventory` を開き直す（2 つ作らない）
- 読み込み中に連打しても `loading` フラグで 1 回にまとまる
- 保存が未解決の人は `open()` が弾く（ブロックからでも同じ）
- 保存が走っている間（閉じた直後。普段は 1 秒未満）も弾く。「保存中です。少し待ってからどうぞ」（1.2.2）
- 救出ファイル（`rescue/<uuid>-*.yml`、`done/` は除く）が残っている人も弾く。「運営の確認待ち」（1.2.2）

### 他プラグインとの競合

- 優先度 **`HIGHEST`** ＋ **`ignoreCancelled = true`**。
- `PlayerInteractEvent#isCancelled()` は `useInteractedBlock() == DENY` と同義（`javap` で確認）。
  つまり **WorldGuard / LWC などがブロックへの干渉を禁じたときは、こちらも開かない。**
  「バニラでは開けない場所で、この GUI だけ開ける」という食い違いを作らないため。
- `setCancelled(true)` は `useInteractedBlock` と `useItemInHand` の**両方**を `DENY` にする
  （`javap` で確認）。GUI を開くときに手に持ったブロックが設置される、は起きない。

### ★ 戦闘中の扱い（新しく空く穴）

`combattag.sk` は `{-combat::blocked::*}` に**コマンド名**（`ec` / `enderchest` / `echest`）を
入れて塞いでいる。**ブロックの右クリックはコマンドではないので、この一覧では塞がらない。**
つまり `block.redirect: true` にすると、**戦闘中でもブロックからは開けてしまう**。

塞ぐには `block.deny-tags` を使う。ここに挙げたスコアボードタグ（バニラの `/tag`）を
1 つでも持っている間、ブロック経由の開封を拒否する。`combattag.sk` に 2 行足して連動させる:

```
# ct_tag() の中（タグを付けるとき）
add "combat" to tags of {_p}
# ct_clear() の中（タグを外すとき）
remove "combat" from tags of {_p}
```

そのうえで `block.deny-tags: ["combat"]`。**Skript 側を直していない間は、
`block.deny-tags` を空のままにせず `block.redirect: false` で入れること。**
`deny-tags` が空のまま `redirect: true` だと、起動 / `/ec reload` のたびに
「戦闘中でもブロックからは開けます」と INFO で出る（動作は変えない）。

> `deny-tags` はタグ名を見るだけなので、combattag 以外の用途（イベント中は開かせない等）
> にもそのまま使える。

### 戻し方（ブロック経由だけ止める）

1. `config.yml` の `block.redirect` を `false`
2. `/ec reload`（GUI を開いている人が 0 人のとき）

jar の入れ替えも再起動も要らない。`/ec` の 54 枠はそのまま残り、
ブロックはバニラの 27 枠に戻る。プラグインごと戻したいときは下の「戻し方」。

## 設定（`config.yml`、既定値）

| キー | 既定 | 意味 |
|---|---|---|
| `title` | `&5エンダーチェスト` | GUI のタイトル。**判定には使っていない** |
| `storage.type` | `yaml` | `yaml`（開発用）/ `mysql`（本番） |
| `storage.mysql.table` | `dom_enderchest` | 起動時に `CREATE TABLE IF NOT EXISTS` で作る |
| `storage.mysql.characterEncoding` | `UTF-8` | **`utf8mb4` と書くと接続できない**（JDBC は Java 側の名前） |
| `storage.mysql.strict` | `true` | 接続失敗で無効化。`false` だと yaml に落ちて保存先が 2 か所に分かれる |
| `levels.source` | `none` | `none` / `mysql` |
| `levels.tables.*` | 上の表のとおり | 表名・カラム名。英数字と `_` 以外は既定値に落とす |
| `levels.cache-seconds` | `60` | レベルの引き直し間隔 |
| `unlock.4/5/6.{mining,fishing,cooking}` | 25/10/10, 50/25/25, 75/40/40 | 0 以下は「その系統では解放できない」 |
| `locked.material` | `GRAY_STAINED_GLASS_PANE` | 未解放枠の見た目 |
| `locked.name` | `&7未解放` | |
| `save.debounce-ticks` | `20` | DB へのまとめ書きの待ち。本物への書き戻しは常に次 tick |
| `save.retry` / `save.retry-seconds` | `3` / `30` | 保存失敗の再試行 |
| `block.redirect` | `true` | エンダーチェストの**ブロック**を右クリックしたときも 54 枠 GUI を開く。`false` で 1.0.0 と同じ |
| `block.deny-tags` | `[]` | このスコアボードタグを持つ間はブロックから開かせない。**戦闘中を塞ぐならここ**（`["combat"]`） |
| `block.deny-message` | `&c戦闘中はエンダーチェストを開けません。` | 上で弾いたときの文言 |

資格情報の既定値は**空**。実値はコードにも config の既定値にも書いていない。

## コマンド

| | |
|---|---|
| `/ec` | 54 枠 GUI を開く |
| `/ec info` | 保存先・レベル元・解放条件・開いている GUI 数 |
| `/ec selftest` | 解放判定の自己検査（`domenderchest.admin`） |
| `/ec reload` | `config.yml` の読み直し。**GUI を開いている人が 0 人のときだけ**通る |

データを消すサブコマンドは存在しない。

## ビルド

```bash
bash build.sh            # → dist/DomEnderChest-1.1.0.jar
```

`javac` 直叩き。サーバー API は `/opt/minecraft/libraries`（Purpur 1.21.8）を自動で拾う。
ビルドの途中で解放判定の自己検査が走り、1 項目でも NG ならビルドが止まる。
起動時にも同じ検査が走り、NG ならプラグインは自分を無効化する。

## 入れるときの手順

### 1. 既存の `ec.sk` を無効化する（★ 先にこれ）

`/ec` は Skript の `ec.sk` が握っている。`ec.sk` を使っているサーバーでは先に無効化する。

Skript は**ファイル名の先頭に `-` を付けたスクリプトを読み込まない**。これが無効化の正攻法。

```bash
# 各サーバーのコンテナ内、またはホストのボリューム上で
mv plugins/Skript/scripts/ec.sk plugins/Skript/scripts/-ec.sk
```

そのうえでコンソールから `sk reload scripts`（サーバー再起動でもよい）。
`sk reload scripts` だけなら**プレイヤーは切れない**。

両方が生きていると `/ec` の取り合いになり、どちらが応答するか読めない。
**必ず `ec.sk` を無効化してからこの jar を入れる。**

`combattag.sk` の戦闘中ブロックは `{-combat::blocked::*}` にコマンド名で入っているので、
`ec` / `enderchest` / `echest` は**コマンドとしては**そのまま塞がれ続ける。
ただし 1.1.0 で増えた**ブロックの右クリックはコマンドではないので塞がらない**。
入れる前に「ブロックから開く（1.1.0〜）★ 戦闘中の扱い」を読んで、
`block.deny-tags` を設定するか `block.redirect: false` にするかを決めること。

### 2. jar を置く

```bash
mv plugins/DomEnderChest-<旧>.jar plugins/DomEnderChest-<旧>.jar.bak-YYYYMMDD   # 入れ替えのとき
cp DomEnderChest-1.1.0.jar plugins/
```

### 3. `config.yml` を書く

`storage.type: mysql` / `levels.source: mysql` にして、CookingPlugin と同じ資格情報を入れる。
`characterEncoding` は **UTF-8**。テーブルは起動時に自動で作られる（既存の表には触らない）。

### 4. 反映

`plugman load DomEnderChest` で再起動なしに入る（開発サーバーで確認済み）。
本番へ入れるタイミングは運営と相談すること。

## 戻し方

1. `plugman unload DomEnderChest`（または jar を外して再起動）
   - `onDisable` で開いている GUI を全部書き切ってから閉じるので、中身は失われない
2. `mv plugins/Skript/scripts/-ec.sk plugins/Skript/scripts/ec.sk` → `sk reload scripts`
3. これで `/ec` は元の 27 枠に戻る。**上 3 段の中身は本物そのものなので、そのまま残る**
4. 下 3 段の中身は `dom_enderchest` テーブルに残り続ける。**テーブルは消さないこと**
   （消すと再導入時に下 3 段が空になる）

## 救出ファイルの戻し方

`plugins/DomEnderChest/rescue/<uuid>-<時刻>.yml` は、下 3 段を保存できなかったときの退避。

- `data` は `ItemStack.serializeItemsAsBytes` の結果を Base64 にしたもの
- **自動では戻さない**。DB 側に古い中身が残っているため、機械的に戻すと複製になる
- 戻すときは DB の現状と付き合わせて、差分だけを運営が手で渡す
- 戻し終わったらファイルを退避（消さずに `.done` を付けるなど）

起動時に救出ファイルが残っていると `SEVERE` でログに出る。

**1.2.2 から: 救出ファイルが残っている人は `/ec`（ブロックからも）を開けない**（「運営の確認待ち」と出る）。
DB に救出前の古い中身が残っているので、開かせると取り出し済みの物がもう一度見えて複製になるため。
1.2.1 以前にできた救出ファイルも対象。解除のしかた:

- `/ec restore <MCID>` で中身を確認し、渡すべき差分だけ取り出す。空になったファイルは `rescue/done/` へ移り、その人は開けるようになる
- 中身が DB と一致していて渡す物が無いと確認できたら、ファイルを手で `rescue/done/` へ移す（**消さない**）

救出ファイルも書けなかったときは保存待ちに残して開かせず、再試行で保存・救出をやり直す。
停止時は走行中の保存を最大 10 秒待ち、終わらなかったものは救出ファイルへ（それも書けなければ中身を Base64 でログに残す）。

## 構成

```
domenderchest/src/main/java/domenderchest/
  DomEnderChestPlugin.java       起動・停止・自己検査・保存先の組み立て
  EcConfig.java                  config.yml の読み取り（識別子の形を縛る）
  unlock/  UnlockCalculator      レベル → 段数。ラチェット。Bukkit 非依存
           UnlockRule            1 段ぶんの OR 条件
           PlayerLevels          採掘 / 釣り / 料理（-1 = 不明）
           UnlockSelfTest        単体で走る自己検査
  storage/ EcStorage             保存先の口。失敗は必ず例外
           EcRecord              1 行ぶん（段数 / 中身 / rev）
           ItemCodec             ItemStack[] ⇔ byte[]（DataVersion 入り）
           MySqlEcStorage        本番用。楽観ロック + GREATEST
           YamlEcStorage         開発用。一時ファイル → ATOMIC_MOVE
  level/   LevelSource           レベルの口（None は「引かない」）
           MySqlLevelSource      SELECT のみ。JOIN しない
  gui/     EcHolder              この GUI であることの唯一の判定材料
           EcSession             1 人ぶんの開いている GUI
           EcManager             開閉・書き戻し・保存・救出
           EcListener            右クリック（ブロック）/ クリック / ドラッグ / クローズ / 退出 / 死亡
  command/ EcCommand             /ec
```


## 1.2.4 の変更点

この節は上記の旧バージョンの救出ファイル運用説明より優先する。

- 切断理由 `DISCONNECT` または `Bukkit.isStopping()` のクローズは同期保存する。
  メインスレッドの保存ロック待ちは 2 秒、取得できなければ保存待ちへ回す。
- 停止時は開いている GUI に加え、未着手キューと再試行待ちも同期で保存する。
  走行中の保存は最大 10 秒待ち、残った依頼だけ救出ファイルへ退避する。
- `open.join-delay-ticks: 40`（既定 2 秒、`0` で無効）で参加直後の開封を待たせる。
- 参加時にローカルの救出ファイルを `saved-at` の古い順で非同期照合する。
  DB の現在の `rev` とファイルの `rev` が一致する場合だけ、既存の楽観ロック保存で自動復元する。
  解放済み段数は減らさず、成功したファイルは `rescue/done/*-auto.yml` へ保存する。
  通常保存とは UUID ロックで直列化し、復元中は拡張 EC の開封を待たせる。
- `/ec restore` で開かれているファイルは自動処理を飛ばす。
  手動返却で一部を取り出して書き戻したファイルは `auto-restore: false` とし、自動復元しない。
- 救出ファイルが残っているだけでは開封を止めない。版不一致、復元中の競合、読込不能などは
  ファイルを残して WARN ログとオンラインの `domenderchest.admin` 保持者へ通知する。
  本人には未復元通知を送らず、運営が `/ec restore <名前>` で DB と照合して差分を返却する。
  同じファイルの要確認通知はサーバー起動中 1 回だけ。新しく退避したファイルも通知する。
- `notify.discord-webhook: ""` に URL を設定すると Discord にも非同期 POST する（空なら送らない）。
  通信タイムアウトは 5 秒。URL はログに出さず、送信失敗はログだけに記録する。
  `notify.server-name: ""` は通知の台名。空なら Bukkit の server name、空の場合はサーバーフォルダ名。

ビルド・自己検査: `PAPER_SERVER=/opt/minecraft-c bash build.sh`。
`UnlockSelfTest` と `SaveQueueSelfTest`（未着手キュー回収・自動復元の版照合を含む）が実行され、
成功すると `dist/DomEnderChest-1.2.4.jar` を生成する。サーバーの起動は不要。
