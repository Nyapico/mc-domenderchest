package domenderchest.storage;

import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;

/**
 * ItemStack 配列 ⇔ byte[]。
 *
 * Paper の {@code ItemStack.serializeItemsAsBytes} / {@code deserializeItemsFromBytes} を使う。
 * これは NBT に DataVersion を埋めてくれるので、将来 MC が上がっても DataFixer で読み直せる。
 * BukkitObjectOutputStream（Java 直列化）は版が上がると読めなくなるので使わない。
 *
 * null と AIR は等価に扱う。配列長は呼び出し側が固定長に整えてから渡す。
 */
public final class ItemCodec {

    /** 空配列は null を返す（DB に無駄な BLOB を書かない） */
    public static byte[] encode(ItemStack[] items) {
        if (items == null) {
            return null;
        }
        ItemStack[] normalized = new ItemStack[items.length];
        boolean anything = false;
        for (int i = 0; i < items.length; i++) {
            ItemStack item = items[i];
            if (item == null || item.getType() == Material.AIR || item.getAmount() <= 0) {
                normalized[i] = new ItemStack(Material.AIR);
            } else {
                normalized[i] = item.clone();
                anything = true;
            }
        }
        if (!anything) {
            return null;
        }
        return ItemStack.serializeItemsAsBytes(normalized);
    }

    /**
     * 固定長 size の配列を返す。空きは null。
     *
     * 読めなかった場合は例外を投げる。ここで黙って空配列を返すと
     * 「中身が消えた GUI」をプレイヤーに見せたうえで、閉じたときに空で上書きしてしまう。
     * 呼び出し側は例外を受けて GUI を開かないこと。
     */
    public static ItemStack[] decode(byte[] blob, int size) {
        ItemStack[] out = new ItemStack[size];
        if (blob == null || blob.length == 0) {
            return out;
        }
        ItemStack[] read = ItemStack.deserializeItemsFromBytes(blob);
        for (int i = 0; i < size && i < read.length; i++) {
            ItemStack item = read[i];
            if (item == null || item.getType() == Material.AIR || item.getAmount() <= 0) {
                continue;
            }
            out[i] = item;
        }
        return out;
    }

    /** 中身が 1 個でもあるか */
    public static boolean isEmpty(ItemStack[] items) {
        if (items == null) {
            return true;
        }
        for (ItemStack item : items) {
            if (item != null && item.getType() != Material.AIR && item.getAmount() > 0) {
                return false;
            }
        }
        return true;
    }

    private ItemCodec() {
    }
}
