package io.github.connerkward.ports;

import io.github.connerkward.currency.Currency;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.trading.ItemCost;

/** Tradewind Currency delegate. Only ever classloaded by {@link Money} when tradewind_currency is present. */
final class MoneyCurrency {
    private MoneyCurrency() {}

    static ItemCost cost(long n) { return Currency.cost(n); }
}
