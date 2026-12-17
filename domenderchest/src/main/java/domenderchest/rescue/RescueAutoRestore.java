package domenderchest.rescue;

import domenderchest.DomEnderChestPlugin;
import domenderchest.gui.EcManager;
import domenderchest.storage.EcRecord;
import domenderchest.storage.EcStorage;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** 参加時に救出ファイルを版照合して戻す。競合した分は運営だけに通知する。 */
public final class RescueAutoRestore implements Listener {
    private final DomEnderChestPlugin plugin;
    private final RescueStore store;
    private final Set<Path> notified = ConcurrentHashMap.newKeySet();
    private final Map<UUID, String> names = new ConcurrentHashMap<>();
    private final String fallbackServerName;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NEVER).build();

    public RescueAutoRestore(DomEnderChestPlugin plugin, RescueStore store) {
        this.plugin = plugin;
        this.store = store;
        String server = Bukkit.getServerName();
        this.fallbackServerName = server == null || server.isBlank()
                ? Bukkit.getWorldContainer().getAbsoluteFile().toPath().normalize().getFileName().toString()
                : server;
        Bukkit.getOnlinePlayers().forEach(p -> names.put(p.getUniqueId(), p.getName()));
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        UUID uuid = player.getUniqueId();
        String name = player.getName();
        names.put(uuid, name);
        EcManager manager = plugin.manager();
        if (!manager.beginRestore(uuid)) {
            return;
        }
        try {
            Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
                try {
                    if (!manager.withSaveLock(uuid, () -> restore(uuid, name, player))) {
                        notifyCandidates(uuid, name, "保存ロック待ち、または停止中のため未復元");
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    notifyCandidates(uuid, name, "復元処理が中断された");
                } catch (RuntimeException e) {
                    // 例外本文や URL などの秘密を通知経路に流さない。
                    plugin.getLogger().warning("救出ファイルの自動復元で例外: " + uuid
                            + " (" + e.getClass().getSimpleName() + ")");
                    notifyCandidates(uuid, name, "復元処理で例外");
                } finally {
                    manager.endRestore(uuid);
                }
            });
        } catch (RuntimeException e) {
            manager.endRestore(uuid);
            plugin.getLogger().warning("救出ファイルの自動復元を開始できなかった: " + uuid);
        }
    }

    /** 呼び側が UUID の保存ロックを保持する。ファイルは毎回ロック後に読み直す。 */
    private void restore(UUID uuid, String name, Player joinedPlayer) {
        for (Path path : store.oldestFirst(uuid)) {
            if (!store.lock(path)) {
                continue; // /ec restore で開かれている。
            }
            try {
                if (!Files.isRegularFile(path)) {
                    continue;
                }
                RescueStore.Entry entry = store.loadForAuto(path, uuid);
                if (entry == null) {
                    notifyUnrestored(path, uuid, name, "読込不能／メタデータ不正", null, null);
                    continue;
                }
                Long dbRev = null;
                try {
                    EcRecord current = plugin.storage().load(uuid);
                    dbRev = current.rev();
                    if (!entry.autoRestorable()) {
                        notifyUnrestored(path, uuid, name, entry.reason() + "（手動返却済みの残り）",
                                entry.rev(), dbRev);
                        continue;
                    }
                    if (RescueFiles.alreadySaved(entry.rev(), dbRev,
                            sameItems(entry.items(), current.extraCopy()))) {
                        store.archiveAlreadySaved(entry);
                        plugin.getLogger().info("救出ファイルの中身は DB に保存済み（停止時の遅れた保存）。返却不要として done/ へ: "
                                + name + " / " + uuid + " / " + path.getFileName());
                        continue;
                    }
                    if (!RescueFiles.canAutoRestore(entry.rev(), dbRev)) {
                        notifyUnrestored(path, uuid, name, entry.reason(), entry.rev(), dbRev);
                        continue;
                    }
                    EcRecord recovered = new EcRecord(uuid,
                            Math.max(current.unlockedRows(), entry.unlockedRows()),
                            entry.items(), entry.rev(), current.fresh());
                    // 既存の楽観ロック経路。競合したら救出ファイルを増やさず元を残す。
                    plugin.storage().save(recovered);
                    try {
                        store.archiveAuto(entry);
                    } catch (Exception e) {
                        notifyUnrestored(path, uuid, name,
                                entry.reason() + "（DB 復元済み、done への移動失敗。二重返却注意）",
                                entry.rev(), recovered.rev());
                    }
                    plugin.getLogger().info("救出ファイルを自動復元: " + name + " / " + uuid
                            + " / " + path.getFileName() + " rev=" + entry.rev() + " -> " + recovered.rev());
                    onMain(() -> {
                        if (joinedPlayer.isOnline() && Bukkit.getPlayer(uuid) == joinedPlayer) {
                            EcManager.msg(joinedPlayer,
                                    "&a前回保存できなかった拡張エンダーチェストの中身を復元しました。");
                        }
                    });
                } catch (EcStorage.StaleWriteException e) {
                    notifyUnrestored(path, uuid, name, entry.reason() + "（復元時の版競合）",
                            entry.rev(), readRev(uuid));
                } catch (Exception e) {
                    notifyUnrestored(path, uuid, name, entry.reason() + "（復元失敗: "
                            + e.getClass().getSimpleName() + "）", entry.rev(), dbRev);
                }
            } finally {
                store.unlock(path);
            }
        }
    }

    private void notifyCandidates(UUID uuid, String name, String reason) {
        for (Path path : store.oldestFirst(uuid)) {
            if (!store.lock(path)) {
                continue;
            }
            try {
                RescueStore.Entry entry = store.loadForAuto(path, uuid);
                notifyUnrestored(path, uuid, name, entry == null ? reason : entry.reason() + "（" + reason + "）",
                        entry == null ? null : entry.rev(), null);
            } finally {
                store.unlock(path);
            }
        }
    }

    /** 新しく退避した時点でも通知する。参加し直すまで運営が気付かない事態を防ぐ。 */
    public void notifySavedRescue(Path path, UUID uuid, long rev, String reason) {
        notifyUnrestored(path, uuid, names.getOrDefault(uuid, uuid.toString()), reason, rev, readRev(uuid));
    }

    private Long readRev(UUID uuid) {
        try {
            return plugin.storage().load(uuid).rev();
        } catch (Exception e) {
            return null;
        }
    }

    private void notifyUnrestored(Path path, UUID uuid, String name, String reason, Long fileRev, Long dbRev) {
        if (!notified.add(path.toAbsolutePath().normalize())) {
            return;
        }
        String server = plugin.config().serverName;
        if (server.isBlank()) {
            server = fallbackServerName;
        }
        String message = "[拡張EC 要確認] プレイヤー=" + name + " UUID=" + uuid
                + " 台=" + server + " ファイル=" + path.getFileName() + " reason=" + reason
                + " ファイル rev=" + revision(fileRev) + " / DB rev=" + revision(dbRev)
                + (fileRev != null && fileRev.equals(dbRev)
                    ? " 次回参加時に自動で判定・復元する（手動で返却しない。停止時の保存が遅れて DB に届いた場合も自動で片付く）"
                    : " /ec restore " + name + " で照合して返却");
        plugin.getLogger().warning(message);
        onMain(() -> {
            for (Player admin : Bukkit.getOnlinePlayers()) {
                if (!admin.getUniqueId().equals(uuid) && admin.hasPermission("domenderchest.admin")) {
                    EcManager.msg(admin, "&e" + message);
                }
            }
        });
        postWebhook(message);
    }

    /** 空き枠（null・AIR・0個）を同一視して全枠を比べる。 */
    static boolean sameItems(org.bukkit.inventory.ItemStack[] a, org.bukkit.inventory.ItemStack[] b) {
        int n = Math.max(a == null ? 0 : a.length, b == null ? 0 : b.length);
        for (int i = 0; i < n; i++) {
            org.bukkit.inventory.ItemStack x = a != null && i < a.length ? a[i] : null;
            org.bukkit.inventory.ItemStack y = b != null && i < b.length ? b[i] : null;
            boolean ex = x == null || x.getType().isAir() || x.getAmount() <= 0;
            boolean ey = y == null || y.getType().isAir() || y.getAmount() <= 0;
            if (ex != ey || (!ex && !x.equals(y))) {
                return false;
            }
        }
        return true;
    }

    private static String revision(Long rev) {
        return rev == null ? "不明" : rev.toString();
    }

    private void onMain(Runnable action) {
        if (Bukkit.isPrimaryThread()) {
            action.run();
        } else if (plugin.isEnabled()) {
            try {
                Bukkit.getScheduler().runTask(plugin, action);
            } catch (RuntimeException ignored) {
                // 停止中はログと webhook に記録が残る。
            }
        }
    }

    private void postWebhook(String message) {
        String webhook = plugin.config().discordWebhook;
        if (webhook.isBlank()) {
            return;
        }
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(webhook))
                    .timeout(Duration.ofSeconds(5))
                    .header("Content-Type", "application/json; charset=UTF-8")
                    .POST(HttpRequest.BodyPublishers.ofString(
                            "{\"content\":" + json(message) + ",\"allowed_mentions\":{\"parse\":[]}}"))
                    .build();
            http.sendAsync(request, HttpResponse.BodyHandlers.discarding())
                    .whenComplete((response, error) -> {
                        if (error != null) {
                            plugin.getLogger().warning("救出通知の Discord 送信に失敗（通信エラー）。");
                        } else if (response.statusCode() < 200 || response.statusCode() >= 300) {
                            plugin.getLogger().warning("救出通知の Discord 送信に失敗（HTTP "
                                    + response.statusCode() + "）。");
                        }
                    });
        } catch (RuntimeException e) {
            // HttpClient の例外本文は URI を含む場合があるので絶対に出さない。
            plugin.getLogger().warning("救出通知の Discord 送信に失敗（設定または送信準備エラー）。");
        }
    }

    private static String json(String value) {
        StringBuilder out = new StringBuilder("\"");
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '"' || c == '\\') {
                out.append('\\').append(c);
            } else if (c < 0x20) {
                out.append(String.format("\\u%04x", (int) c));
            } else {
                out.append(c);
            }
        }
        return out.append('"').toString();
    }
}
