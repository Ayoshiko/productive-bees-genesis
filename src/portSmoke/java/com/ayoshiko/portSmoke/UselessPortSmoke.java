package com.ayoshiko.portSmoke;

import appeng.api.stacks.AEItemKey;
import com.ayoshiko.productivebeesgenesis.mek.ae2.UselessResourceRecipes;
import com.ayoshiko.productivebeesgenesis.resource.ResourceCentrifugeRecipe;
import com.ayoshiko.productivebeesgenesis.resource.ResourceKey;
import com.ayoshiko.productivebeesgenesis.resource.ResourceProductionRecipe;
import com.ayoshiko.productivebeesgenesis.util.PbDataComponents;
import com.google.gson.JsonArray;
import com.sorrowmist.useless.compat.forge1201.recipe.RecipeHolder;
import com.sorrowmist.useless.content.recipe.AlloyFurnaceRecipeManager;
import com.sorrowmist.useless.content.recipe.adapters.productivebees.CentrifugeRecipeAdapter;
import cy.jdkdigital.productivebees.common.recipe.CentrifugeRecipe;
import cy.jdkdigital.productivebees.init.ModFluids;
import cy.jdkdigital.productivebees.init.ModItems;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraftforge.fluids.FluidStack;

import java.util.List;
import java.util.Map;

import static com.ayoshiko.portSmoke.MachineUpgradePortSmoke.check;

/** Keep all optional types outside the class loaded by the minimum server profile. */
final class UselessPortSmoke {
    private UselessPortSmoke() {}

    static void verify(ServerLevel level, JsonArray checks) {
        var manager = AlloyFurnaceRecipeManager.getInstance();
        var adapter = manager.getRegisteredAdapters().stream()
                .filter(a -> manager.getAdapterSourceId(a).equals("productivebeesgenesis")).findFirst()
                .orElseThrow(() -> new AssertionError("Local Useless adapter was not registered"));
        var bridge = (UselessResourceRecipes.Centrifuging) adapter;
        check(!bridge.getGeneratedRecipes(level).isEmpty(), "Useless RecipeHolder source enumeration failed");
        checks.add("Useless 20.2.5.6 adapter registration and source enumeration");
        var nativeKey = AEItemKey.of(Items.DIAMOND);
        var key = ResourceKey.aeKey(nativeKey.getType().getId(), nativeKey.getId(), nativeKey.toTag());
        var conversion = new ResourceCentrifugeRecipe(ResourceLocation.parse("productivebees:iron"),
                List.of(new ResourceProductionRecipe.Output(key, 4, 1)), 20, false);
        var converted = bridge.convertAll(new RecipeHolder<>(ResourceLocation.parse("genesis_port_smoke:useless"), conversion), level);
        check(converted.size() == 2 && converted.stream().allMatch(result -> result.keyOutputs().stream()
                .anyMatch(output -> output.what().equals(nativeKey) && output.amount() > 0)),
                "Useless native ME outputs could not be built");
        checks.add("Useless comb/block recipe construction with native ME outputs");
        verifyMyriad(level, manager, bridge);
        checks.add("Myriad PB/Useless single NBT-specific conversion, wax and 100 mB honey only, 200 ticks and 2000 FE");
    }

    private static void verifyMyriad(ServerLevel level, AlloyFurnaceRecipeManager manager,
                                     UselessResourceRecipes.Centrifuging bridge) {
        var id = ResourceLocation.parse("productivebees:centrifuge/myriadcreations");
        var recipe = level.getRecipeManager().byKey(id).filter(CentrifugeRecipe.class::isInstance)
                .map(CentrifugeRecipe.class::cast).orElseThrow(() -> new AssertionError("Missing PB recipe " + id));
        var wax = new ItemStack(ModItems.WAX.get());
        var honey = recipe.getFluidOutputs();
        var items = recipe.getRecipeOutputs();
        check(recipe.itemOutput.size() == 1 && items.size() == 1 && items.keySet().iterator().next().is(wax.getItem()),
                "Myriad PB recipe has an unresolved or unexpected item output");
        check(honey != null && honey.getFirst() == ModFluids.HONEY.get() && honey.getSecond() == 100
                        && recipe.getProcessingTime() == 200, "Myriad PB honey amount or processing time changed");

        var adapters = manager.getRegisteredAdapters().stream().filter(CentrifugeRecipeAdapter.class::isInstance)
                .map(CentrifugeRecipeAdapter.class::cast).toList();
        check(adapters.size() == 1, "Expected one registered PB centrifuge adapter, got " + adapters.size());
        var adapter = adapters.get(0);
        var conversions = adapter.convertAll(new RecipeHolder<>(id, recipe), level);
        check(conversions.size() == 1, "Expected one Myriad conversion, got " + conversions.size());
        var furnace = conversions.get(0);
        check(furnace.inputs().size() == 1 && furnace.inputs().get(0).count() == 1L && furnace.inputs().get(0).consumed()
                        && furnace.inputFluids().isEmpty() && furnace.keyInputs().isEmpty(),
                "Myriad conversion must consume exactly one comb");
        var bee = ResourceLocation.parse("productivebees:myriadcreations");
        var blank = new ItemStack(ModItems.CONFIGURABLE_HONEYCOMB.get());
        var myriad = blank.copy();
        PbDataComponents.setBeeType(myriad, bee);
        var iron = blank.copy();
        PbDataComponents.setBeeType(iron, ResourceLocation.parse("productivebees:iron"));
        var block = new ItemStack(ModItems.CONFIGURABLE_COMB_BLOCK.get());
        PbDataComponents.setBeeType(block, bee);
        for (var ingredient : List.of(recipe.ingredient, furnace.inputs().get(0).ingredient())) {
            check(ingredient.test(myriad) && !ingredient.test(blank) && !ingredient.test(iron) && !ingredient.test(block),
                    "Myriad input lost comb identity or bee NBT in " + ingredient.getClass().getSimpleName());
        }

        // PB machines roll random combs at runtime. The static alloy recipe must never emit a blank comb.
        check(furnace.outputs().size() == 1 && ItemStack.matches(furnace.outputs().get(0), wax)
                        && furnace.keyOutputs().isEmpty(), "Myriad conversion must output only one wax and no ME keys");
        check(furnace.outputFluids().size() == 1 && furnace.outputFluids().get(0)
                .isFluidStackIdentical(new FluidStack(ModFluids.HONEY.get(), 100)), "Expected exactly 100 mB of honey");
        check(furnace.energy() == 2_000L && furnace.processTime() == 200, "Myriad conversion cost changed");
        var matches = adapter.findMatchingRecipes(level, Map.of(), Map.of(), Map.of(), adapter.getMoldItem(),
                List.of(myriad.copy()));
        check(matches.size() == 1 && matches.get(0).id().equals(id),
                "Expected one matching PB Myriad recipe, got " + matches.stream().map(RecipeHolder::id).toList());
        check(bridge.getGeneratedRecipes(level).stream().noneMatch(holder -> holder.value().units(myriad) > 0
                && !bridge.convertAll(holder, level).isEmpty()), "Genesis registered a duplicate Myriad conversion");
        var found = manager.findRecipe(level, List.of(myriad.copy()), List.of(), adapter.getMoldItem());
        check(found != null && found.id().equals(furnace.id()), "Useless lookup did not select the PB Myriad recipe");
    }
}
