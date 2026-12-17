package domenderchest.rescue;

import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.UUID;

/**
 * 救出 GUI であることの唯一の判定材料。
 *
 * <p><b>タイトルでは判定しない。</b>{@code EcHolder} と別クラスにしてあるので、
 * 本体のエンダーチェスト GUI の処理とは絶対に混ざらない。
 */
public final class RescueHolder implements InventoryHolder {

    /** 一覧か、中身か。 */
    public enum Screen { LIST, CONTENT }

    private final Screen screen;
    private final UUID target;
    private final String targetName;
    /** LIST のとき: スロット順に並べた候補。CONTENT のときは null。 */
    private final List<RescueStore.Entry> entries;
    /** CONTENT のとき: 開いている1件。LIST のときは null。 */
    private final RescueStore.Entry entry;
    private Inventory inventory;

    private RescueHolder(Screen screen, UUID target, String targetName,
                         List<RescueStore.Entry> entries, RescueStore.Entry entry) {
        this.screen = screen;
        this.target = target;
        this.targetName = targetName;
        this.entries = entries;
        this.entry = entry;
    }

    public static RescueHolder list(UUID target, String targetName, List<RescueStore.Entry> entries) {
        return new RescueHolder(Screen.LIST, target, targetName, entries, null);
    }

    public static RescueHolder content(UUID target, String targetName, RescueStore.Entry entry) {
        return new RescueHolder(Screen.CONTENT, target, targetName, null, entry);
    }

    public void attach(Inventory inventory) {
        this.inventory = inventory;
    }

    public Screen screen() {
        return screen;
    }

    public UUID target() {
        return target;
    }

    public String targetName() {
        return targetName;
    }

    public List<RescueStore.Entry> entries() {
        return entries;
    }

    public RescueStore.Entry entry() {
        return entry;
    }

    @Override
    public @NotNull Inventory getInventory() {
        return inventory;
    }
}
