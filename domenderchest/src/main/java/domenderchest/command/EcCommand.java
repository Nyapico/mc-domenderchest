package domenderchest.command;

import domenderchest.DomEnderChestPlugin;
import domenderchest.rescue.RescueGui;
import domenderchest.rescue.RescueStore;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import domenderchest.unlock.UnlockCalculator;
import domenderchest.unlock.UnlockRule;
import domenderchest.unlock.UnlockSelfTest;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** /ec … GUI を開く / info / reload / selftest。<b>データを消すサブコマンドは無い。</b> */
public final class EcCommand implements CommandExecutor, TabCompleter {

    private final DomEnderChestPlugin plugin;

    public EcCommand(DomEnderChestPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage("プレイヤーから実行すること。");
                return true;
            }
            plugin.manager().open(player);
            return true;
        }

        String sub = args[0].toLowerCase();
        switch (sub) {
            case "restore" -> {
                return restore(sender, args);
            }
            case "info" -> {
                sender.sendMessage("[DomEnderChest] 保存先: " + plugin.storage().describe());
                sender.sendMessage("[DomEnderChest] レベル: " + plugin.levelSource().describe());
                sender.sendMessage("[DomEnderChest] 開いている GUI: " + plugin.manager().openCount()
                        + " / 未保存: " + plugin.manager().pendingCount());
                for (int row = UnlockCalculator.BASE_ROWS + 1;
                     row <= UnlockCalculator.MAX_ROWS; row++) {
                    UnlockRule rule = plugin.config().calculator.ruleFor(row);
                    sender.sendMessage("[DomEnderChest] " + row + " 段目（" + row * 9 + " 枠）: "
                            + (rule == null ? "解放不能" : rule.describe() + " のどれか 1 つ"));
                }
                return true;
            }
            case "selftest" -> {
                if (!sender.hasPermission("domenderchest.admin")) {
                    sender.sendMessage("権限がありません。");
                    return true;
                }
                List<String> failures = UnlockSelfTest.run();
                if (failures.isEmpty()) {
                    sender.sendMessage("[DomEnderChest] 解放判定の自己検査: 全項目 OK");
                } else {
                    sender.sendMessage("[DomEnderChest] 解放判定の自己検査: "
                            + failures.size() + " 件 NG");
                    failures.forEach(f -> sender.sendMessage("  - " + f));
                }
                return true;
            }
            case "reload" -> {
                if (!sender.hasPermission("domenderchest.admin")) {
                    sender.sendMessage("権限がありません。");
                    return true;
                }
                if (plugin.manager().openCount() > 0) {
                    // 開いている GUI の解放段数は開いた時点のもの。
                    // 途中で条件表を差し替えると表示とロック範囲がずれる
                    sender.sendMessage("[DomEnderChest] GUI を開いている人が "
                            + plugin.manager().openCount() + " 人います。全員が閉じてから実行してください。");
                    return true;
                }
                if (!plugin.manager().saveIdle()) {
                    // 読み直しは保存先を閉じて開き直す。走っている保存・保存待ちがあると、それが失われる
                    sender.sendMessage("[DomEnderChest] 保存中・保存待ちのものがあります（未保存: "
                            + plugin.manager().pendingCount() + "）。少し待ってから実行してください。");
                    return true;
                }
                plugin.reloadEverything();
                sender.sendMessage("[DomEnderChest] config.yml を読み直しました。保存先: "
                        + plugin.storage().describe());
                return true;
            }
            default -> {
                sender.sendMessage("使い方: /ec [info|reload|selftest]");
                return true;
            }
        }
    }

    /**
     * /ec restore &lt;MCID&gt; … その人の救出ファイルを GUI で開く。
     *
     * <p><b>自動では配らない。</b>運営が中身を見て、自分で取り出して手渡す。
     * 取り出した残りは閉じたときに書き戻し、空になったファイルだけ done/ へ移る。
     * DB 側に古い中身が残っているので、そのまま自動返却すると複製になるため。
     */
    private boolean restore(CommandSender sender, String[] args) {
        if (!sender.hasPermission("domenderchest.admin")) {
            sender.sendMessage("権限がありません。");
            return true;
        }
        if (!(sender instanceof Player staff)) {
            sender.sendMessage("GUI を開くのでプレイヤーから実行すること。");
            return true;
        }
        if (args.length < 2) {
            sender.sendMessage("使い方: /ec restore <MCID|UUID>");
            return true;
        }
        UUID target = resolve(args[1]);
        if (target == null) {
            sender.sendMessage("その人が分かりません: " + args[1]
                    + "（一度もこのサーバーに入っていない可能性。UUID でも指定できます）");
            return true;
        }
        RescueStore store = plugin.rescueStore();
        List<RescueStore.Entry> entries = store.find(target);
        if (entries.isEmpty()) {
            sender.sendMessage(args[1] + " の救出ファイルはありません（残り "
                    + store.countOutstanding() + " 件）。");
            return true;
        }
        if (entries.size() == 1) {
            RescueStore.Entry only = entries.get(0);
            if (!store.lock(only.path())) {
                sender.sendMessage("そのファイルは他の人が開いています。");
                return true;
            }
            RescueGui.openContent(staff, target, args[1], only);
            return true;
        }
        sender.sendMessage(args[1] + " の救出ファイルは " + entries.size() + " 件あります。");
        RescueGui.openList(staff, target, args[1], entries);
        return true;
    }

    /** MCID か UUID から UUID を引く。統合版の人も usercache に載るので同じ経路で引ける。 */
    private UUID resolve(String raw) {
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException ignored) {
            // MCID として引き直す
        }
        Player online = Bukkit.getPlayerExact(raw);
        if (online != null) {
            return online.getUniqueId();
        }
        OfflinePlayer cached = Bukkit.getOfflinePlayerIfCached(raw);
        return cached == null ? null : cached.getUniqueId();
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command,
                                      String label, String[] args) {
        List<String> out = new ArrayList<>();
        if (args.length == 1) {
            out.add("info");
            if (sender.hasPermission("domenderchest.admin")) {
                out.add("reload");
                out.add("selftest");
                out.add("restore");
            }
            out.removeIf(s -> !s.startsWith(args[0].toLowerCase()));
        }
        return out;
    }
}
