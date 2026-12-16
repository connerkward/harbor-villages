package io.github.connerkward.ports;

import com.google.common.collect.ImmutableSet;
import com.mojang.logging.LogUtils;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.ai.village.poi.PoiType;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.common.BasicItemListing;
import net.neoforged.neoforge.event.village.VillagerTradesEvent;
import net.neoforged.neoforge.registries.RegisterEvent;
import org.slf4j.Logger;

import java.util.List;

/**
 * tradewind_harbor_villages:shipwright claims smallships:dockyard (registered only when Small Ships is loaded and its dockyard block exists;
 * Small Ships 2.0.2 for 1.21.1 registers the block and no POI of its own). No custom blocks/items.
 */
public final class Shipwright {
    private static final Logger LOG = LogUtils.getLogger();
    static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath(PortsMod.MODID, "shipwright");
    static final ResourceKey<PoiType> POI_KEY = ResourceKey.create(Registries.POINT_OF_INTEREST_TYPE, ID);
    static VillagerProfession profession;

    /** {modid:item, emeraldCost, count, maxUses, xp, villagerLevel}. Items missing from the registry are skipped. */
    static final List<Object[]> TRADES = List.of(
            new Object[]{"smallships:cotton_sails", 6, 1, 12, 2, 1},
            new Object[]{"smallships:iron_scantlings", 5, 4, 12, 5, 2},
            new Object[]{"smallships:copper_plating", 5, 4, 12, 5, 2},
            new Object[]{"smallships:fine_grain_powder", 4, 4, 12, 10, 3},
            new Object[]{"smallships:cannon_ball", 4, 4, 12, 10, 3},
            new Object[]{"smallships:chained_shot", 6, 4, 8, 15, 4},
            new Object[]{"smallships:grape_shot", 6, 4, 8, 15, 4},
            new Object[]{"smallships:cannon", 24, 1, 3, 30, 5}
    );

    public static void onRegister(RegisterEvent e) {
        if (!ModList.get().isLoaded("smallships")) return;
        if (e.getRegistryKey().equals(Registries.POINT_OF_INTEREST_TYPE)) {
            Block dockyard = BuiltInRegistries.BLOCK.get(ResourceLocation.fromNamespaceAndPath("smallships", "dockyard"));
            if (dockyard == Blocks.AIR) {
                LOG.warn("[ports] smallships loaded but smallships:dockyard not found; shipwright disabled");
                return;
            }
            e.register(Registries.POINT_OF_INTEREST_TYPE, h ->
                    h.register(ID, new PoiType(ImmutableSet.copyOf(dockyard.getStateDefinition().getPossibleStates()), 1, 1)));
        }
        if (e.getRegistryKey().equals(Registries.VILLAGER_PROFESSION)) {
            e.register(Registries.VILLAGER_PROFESSION, h -> {
                profession = new VillagerProfession("tradewind_harbor_villages.shipwright", p -> p.is(POI_KEY), p -> p.is(POI_KEY),
                        ImmutableSet.of(), ImmutableSet.of(), SoundEvents.VILLAGER_WORK_FISHERMAN);
                h.register(ID, profession);
            });
        }
    }

    public static void onTrades(VillagerTradesEvent e) {
        if (profession == null || e.getType() != profession) return;
        int added = 0;
        for (Object[] t : TRADES) {
            Item item = BuiltInRegistries.ITEM.get(ResourceLocation.parse((String) t[0]));
            if (item == Items.AIR) continue;
            final int price = (int) t[1], count = (int) t[2], uses = (int) t[3], xp = (int) t[4];
            // lazy: the price is read from the currency when a villager rolls the offer, so a swap needs no edit
            e.getTrades().get((int) t[5]).add((trader, random) ->
                    new MerchantOffer(Money.cost(price), new ItemStack(item, count), uses, xp, 0.05f));
            added++;
        }
        LOG.info("[ports] shipwright trades registered: {}", added);
    }

    private Shipwright() {}
}
