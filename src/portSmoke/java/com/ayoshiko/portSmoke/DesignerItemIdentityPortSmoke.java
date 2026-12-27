package com.ayoshiko.portSmoke;

import com.ayoshiko.productivebeesgenesis.apiary.BeeSpawnEggHelper;
import com.ayoshiko.productivebeesgenesis.authoring.BeeDesignerEggs;
import com.ayoshiko.productivebeesgenesis.port.DataComponents;
import com.ayoshiko.productivebeesgenesis.port.ForgeComponents;
import com.ayoshiko.productivebeesgenesis.util.PbDataComponents;
import com.google.gson.JsonArray;
import cy.jdkdigital.productivebees.common.item.BeeCage;
import cy.jdkdigital.productivebees.init.ModItems;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.List;
import java.util.function.Consumer;

/** Exercise old physical stacks after the PB12 reload listener publishes a repaired alias. */
final class DesignerItemIdentityPortSmoke {
    private DesignerItemIdentityPortSmoke() {}

    static void verify(ItemStack packed, String old, String next, JsonArray checks) {
        var oldId = ResourceLocation.parse(old);
        var nextId = ResourceLocation.parse(next);
        var before = packed.getTag().copy();
        check(old.equals(before.getString("type")) && next.equals(BeeCage.getBeeType(packed))
                        && next.equals(ForgeComponents.get(packed, DataComponents.CUSTOM_DATA).copyTag().getString("type")),
                "The existing PB12 cage did not expose the resolved identity");
        verifyStorage(packed, tag -> tag.putString("type", next));
        check(before.equals(packed.getTag()), "The loaded cage was changed by a read");

        var egg = BeeDesignerEggs.egg(old);
        var comb = new ItemStack(ModItems.CONFIGURABLE_HONEYCOMB.get(), 19);
        var block = new ItemStack(ModItems.CONFIGURABLE_COMB_BLOCK.get(), 3);
        PbDataComponents.setBeeType(comb, oldId);
        PbDataComponents.setBeeType(block, oldId);
        check(nextId.equals(BeeSpawnEggHelper.getBeeType(egg)) && nextId.equals(BeeDesignerEggs.bee(egg))
                        && next.equals(ForgeComponents.get(egg, DataComponents.ENTITY_DATA).copyTag().getString("type")),
                "The existing configurable spawn egg did not expose its resolved identity");
        for (var stack : List.of(egg, comb, block)) {
            var canonical = stack.copy();
            PbDataComponents.setBeeType(canonical, nextId);
            check(PbDataComponents.getBeeType(stack).equals(nextId) && PbDataComponents.rawBeeType(stack).equals(oldId)
                            && stack.getHoverName().getString().equals(canonical.getHoverName().getString()),
                    "PB12 item view still used the alias: " + stack);
            verifyStorage(stack, tag -> tag.getCompound("EntityTag").putString("type", next));
        }

        var carrier = new ItemStack(Items.PAPER);
        var tag = carrier.getOrCreateTag();
        tag.putString("type", old);
        tag.putLong("foreign_data", Long.MAX_VALUE);
        PbDataComponents.setBeeType(carrier, oldId);
        var list = new ListTag();
        list.add(before.copy());
        list.add(egg.getTagElement("EntityTag").copy());
        var foreign = new CompoundTag();
        foreign.putString("id", "minecraft:bee");
        foreign.putString("type", old);
        list.add(foreign);
        tag.put("residents", list);
        verifyStorage(carrier, copy -> {
            var residents = copy.getList("residents", 10);
            residents.getCompound(0).putString("type", next);
            residents.getCompound(1).putString("type", next);
        });
        check(old.equals(before.getString("type")) && old.equals(list.getCompound(0).getString("type")),
                "Migrating a nested resident mutated the original container");
        checks.add("PB12 aliased cage, spawn egg, honeycomb, comb block and nested residents resolve on read and save without mutating the source or foreign NBT");
    }

    private static void verifyStorage(ItemStack stack, Consumer<CompoundTag> migrate) {
        var original = stack.getTag().copy();
        var expected = original.copy();
        migrate.accept(expected);
        int hash = stack.getTag().hashCode();
        var earlier = new CompoundTag();
        earlier.putString("id", BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
        earlier.putByte("Count", (byte) stack.getCount());
        earlier.put("tag", original.copy());
        var loaded = ItemStack.of(earlier);
        var saved = stack.save(new CompoundTag());
        check(loaded.is(stack.getItem()) && loaded.getCount() == stack.getCount() && expected.equals(loaded.getTag())
                        && expected.equals(saved.getCompound("tag")) && ItemStack.matches(loaded, ItemStack.of(saved.copy()))
                        && original.equals(earlier.getCompound("tag")) && original.equals(stack.getTag()) && hash == stack.getTag().hashCode(),
                "PB12 storage migration changed identity, quantity, source or unrelated data: " + earlier + " -> " + saved);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
