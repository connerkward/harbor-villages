package io.github.connerkward.ports;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.trading.ItemCost;
import net.neoforged.fml.ModList;

/**
 * Money seam for tradewind_harbors. With tradewind_currency installed everything delegates to its Currency; otherwise a
 * configurable fallback item is used ([money] in the common config, default minecraft:emerald, 1 unit = 1 item).
 */
public final class Money {
    private Money() {}

    private static Boolean present;

    public static boolean currencyMod() {
        if (present == null) {
            ModList ml = ModList.get();
            if (ml == null) return false;
            present = ml.isLoaded("tradewind_currency");
        }
        return present;
    }

    private static Item item() {
        ResourceLocation id = ResourceLocation.tryParse(PortsConfig.MONEY_ITEM.get());
        Item it = id == null ? Items.AIR : BuiltInRegistries.ITEM.get(id);
        return it == Items.AIR ? Items.EMERALD : it;
    }

    private static int per() { return PortsConfig.MONEY_ITEMS_PER_UNIT.get(); }

    /** Trade input worth n units. */
    public static ItemCost cost(long n) {
        if (currencyMod()) return MoneyCurrency.cost(n);
        return new ItemCost(item(), MoneyMath.slotCount(n, per()));
    }
}
