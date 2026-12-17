package domenderchest.gui;

import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;

/**
 * この GUI であることの唯一の判定材料。
 *
 * <p><b>タイトルでは判定しない。</b>金床でリネームしたチェストや、たまたま同じ名前の
 * 別 GUI を「自分の GUI」と誤認すると、そこに置いたアイテムを保存側に取り込んでしまい
 * 複製が成立する。
 *
 * <p>ホルダーはセッションごとに新しく作る。同一性（==）で「いま開いているセッションか」まで
 * 判定できるので、古い GUI が画面に残っていても操作を通さない。
 */
public final class EcHolder implements InventoryHolder {

    private final EcSession session;
    private Inventory inventory;

    EcHolder(EcSession session) {
        this.session = session;
    }

    void attach(Inventory inventory) {
        this.inventory = inventory;
    }

    public EcSession session() {
        return session;
    }

    @Override
    public Inventory getInventory() {
        return inventory;
    }
}
