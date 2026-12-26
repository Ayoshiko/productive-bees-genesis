package com.ayoshiko.portSmoke;

import com.ayoshiko.productivebeesgenesis.MyriadCreationsEventHandler;
import com.ayoshiko.productivebeesgenesis.config.ModConfig;
import com.ayoshiko.productivebeesgenesis.util.MyriadRecipeGate;
import com.ayoshiko.productivebeesgenesis.util.MyriadRecipeProcessor;
import com.ayoshiko.productivebeesgenesis.util.PBConstants;
import com.ayoshiko.productivebeesgenesis.util.RecipeIngredientFactory;
import com.ayoshiko.productivebeesgenesis.util.RecipeReloadRetryManager;
import com.electronwill.nightconfig.core.CommentedConfig;
import com.google.gson.JsonArray;
import com.google.gson.JsonParser;
import com.mojang.authlib.GameProfile;
import cy.jdkdigital.productivebees.common.entity.bee.ConfigurableBee;
import cy.jdkdigital.productivebees.common.recipe.BeeBreedingRecipe;
import cy.jdkdigital.productivebees.common.recipe.BeeConversionRecipe;
import cy.jdkdigital.productivebees.common.recipe.BeeFishingRecipe;
import cy.jdkdigital.productivebees.common.recipe.BeeSpawningRecipe;
import cy.jdkdigital.productivebees.init.ModBlocks;
import cy.jdkdigital.productivebees.init.ModItems;
import cy.jdkdigital.productivebees.util.BeeHelper;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.UUID;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.level.biome.Biomes;
import net.minecraftforge.common.crafting.conditions.ICondition;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.fml.config.ConfigTracker;

/** Test the published PB12 recipes first, then exercise alternative settings entirely in memory. */
final class AcquisitionPortSmoke {
    private static final String MYRIAD = PBConstants.MYRIADCREATIONS_TYPE_STRING;
    private static final String IRON = "productivebees:iron";
    private static final String GOLD = "productivebees:gold";
    private static final ResourceLocation BREEDING = id("bee_breeding");
    private static final ResourceLocation CONVERSION = id("bee_conversion");
    private static final ResourceLocation SPAWNING = id("bee_spawning");
    private static final ResourceLocation FISHING = id("bee_fishing");

    private AcquisitionPortSmoke() {}

    static void verify(ServerLevel level, JsonArray checks) {
        check(!RecipeReloadRetryManager.hasPendingRetry(),
                "Myriad acquisition was checked before the initial configuration retry finished");
        var manager = level.getRecipeManager();
        var breeding = (BeeBreedingRecipe) manager.byKey(BREEDING).orElseThrow();
        var conversion = (BeeConversionRecipe) manager.byKey(CONVERSION).orElseThrow();
        var parents = new BeeHelper.IdentifierInventory(MYRIAD, MYRIAD);
        check(MyriadCreationsEventHandler.isMyriadCreationsEnabled(), "Myriad is disabled in the default server fixture");
        check(manager.byKey(SPAWNING).isEmpty(), "Published Myriad nest recipe remained after the configuration retry");
        check(manager.byKey(FISHING).isEmpty(), "Published Myriad fishing recipe remained after the configuration retry");
        check(breeding.ingredients.size() == 2 && breeding.ingredients.stream().allMatch(MyriadRecipeGate::isMyriad)
                        && MyriadRecipeGate.isMyriad(breeding.offspring)
                        && BeeHelper.getBreedingRecipes(parents, level).contains(breeding),
                "PB12 did not find the explicit Myriad breeding recipe");
        check(conversion.chance == 100 && MyriadRecipeGate.isMyriad(conversion.result)
                        && conversion.matches(new BeeHelper.IdentifierInventory("minecraft:bee", "minecraft:stick"), level)
                        && !conversion.matches(new BeeHelper.IdentifierInventory("minecraft:bee", "minecraft:dirt"), level),
                "Expected guaranteed Myriad stick conversion, PB12 chance=" + conversion.chance);
        verifyInteraction(level, true);
        checks.add("PB12 published Myriad breeding and guaranteed stick conversion, with fishing and nesting off by default");

        // Both disabled recipes must also deserialize successfully from the actual data pack.
        var spawning = (BeeSpawningRecipe) source(level, SPAWNING);
        var fishing = (BeeFishingRecipe) source(level, FISHING);
        var processor = new MyriadRecipeProcessor(new RecipeIngredientFactory(level.registryAccess()));
        var spec = ModConfig.GAMEPLAY_SERVER_SPEC;
        var original = ConfigTracker.INSTANCE.configSets().get(net.minecraftforge.fml.config.ModConfig.Type.SERVER)
                .stream().filter(config -> ModConfig.GAMEPLAY_SERVER_FILE_NAME.equals(config.getFileName()))
                .findFirst().orElseThrow().getConfigData();
        check(original != null, "Missing gameplay config for Myriad acquisition");
        var temporary = CommentedConfig.inMemory();
        spec.correct(temporary);
        try {
            spec.setConfig(temporary);
            var config = ModConfig.SERVER;
            check(config.breedingEnabled.get() && config.conversionEnabled.get()
                            && !config.spawningEnabled.get() && !config.fishingEnabled.get()
                            && processor.processRecipe(spawning) == null && processor.processRecipe(fishing) == null,
                    "Myriad acquisition defaults changed");
            config.spawningEnabled.set(true);
            config.fishingEnabled.set(true);
            verifyBiomes(level, processor, spawning, fishing);
            checks.add("PB12 stone nest, honey treat, Forge plains tag, legacy tag, single biome and ocean fishing filters");

            config.breedingParent1.set(IRON);
            config.breedingParent2.set(GOLD);
            var cross = (BeeBreedingRecipe) processor.processRecipe(breeding);
            check(cross.matches(new BeeHelper.IdentifierInventory(IRON, GOLD), level)
                            && cross.matches(new BeeHelper.IdentifierInventory(GOLD, IRON), level)
                            && !cross.matches(new BeeHelper.IdentifierInventory(IRON, IRON), level)
                            && MyriadRecipeGate.isMyriad(cross.offspring), "Configured Myriad breeding parents were lost");
            config.conversionSource.set(IRON);
            config.conversionItem.set("minecraft:apple");
            for (int percent : new int[]{0, 1, 37, 100}) {
                config.conversionChance.set(percent / 100.0);
                var converted = (BeeConversionRecipe) processor.processRecipe(conversion);
                check(converted.chance == percent && MyriadRecipeGate.isMyriad(converted.result)
                                && converted.matches(new BeeHelper.IdentifierInventory(IRON, "minecraft:apple"), level)
                                && !converted.matches(new BeeHelper.IdentifierInventory("minecraft:bee", "minecraft:apple"), level),
                        "PB12 conversion percentage or input changed at " + percent);
            }
            config.breedingEnabled.set(false);
            config.conversionEnabled.set(false);
            check(processor.processRecipe(breeding) == null && processor.processRecipe(conversion) == null,
                    "Explicit Myriad breeding or conversion ignored its switch");
            config.breedingEnabled.set(true);
            config.conversionEnabled.set(true);
            MyriadCreationsEventHandler.publishEnabled(false);
            check(processor.processRecipe(breeding) == null && processor.processRecipe(conversion) == null
                            && processor.processRecipe(spawning) == null && processor.processRecipe(fishing) == null
                            && BeeHelper.getBreedingRecipes(parents, level).isEmpty()
                            && !cross.matches(new BeeHelper.IdentifierInventory(IRON, GOLD), level),
                    "Disabled Myriad acquisition survived processing or PB12 self-breeding");
            verifyInteraction(level, false);
            var other = RecipeIngredientFactory.getBeeIngredient(IRON);
            var shared = new BeeSpawningRecipe(SPAWNING, Ingredient.of(Items.OAK_LOG), Ingredient.of(Items.APPLE),
                    List.of(other, spawning.output.get(0)), "#minecraft:is_ocean");
            var retained = (BeeSpawningRecipe) processor.processRecipe(shared);
            check(retained.output.equals(List.of(other)) && retained.ingredient == shared.ingredient
                            && retained.spawnItem == shared.spawnItem && retained.biomeKey.equals(shared.biomeKey),
                    "Disabling Myriad changed the other output or conditions of a shared nest");
            checks.add("PB12 configured parents and conversion percentages, individual switches, master shutdown and shared nest retention");
        } finally {
            MyriadCreationsEventHandler.publishEnabled(true);
            spec.setConfig(original);
        }
        check(BeeHelper.getBreedingRecipes(parents, level).contains(breeding), "Myriad breeding did not resume");
    }

    private static void verifyInteraction(ServerLevel level, boolean enabled) {
        var player = new FakePlayer(level, new GameProfile(new UUID(0, 129), "[PBG_Myriad]"));
        var stick = new ItemStack(Items.STICK);
        var bee = EntityType.BEE.create(level);
        check(bee != null, "Missing vanilla bee for Myriad conversion");
        var result = BeeHelper.itemInteract(bee, stick, level, new CompoundTag(), player);
        check(enabled ? result instanceof ConfigurableBee converted && MYRIAD.equals(converted.getBeeType()) && stick.isEmpty()
                        : result == null && stick.getCount() == 1,
                "PB12 conversion returned the wrong bee or consumed the wrong number of sticks, enabled=" + enabled);
    }

    private static void verifyBiomes(ServerLevel level, MyriadRecipeProcessor processor,
                                     BeeSpawningRecipe spawning, BeeFishingRecipe fishing) {
        var registry = level.registryAccess().registryOrThrow(Registries.BIOME);
        var plains = registry.getHolderOrThrow(Biomes.PLAINS);
        var meadow = registry.getHolderOrThrow(Biomes.MEADOW);
        var ocean = registry.getHolderOrThrow(Biomes.OCEAN);
        var tag = TagKey.create(Registries.BIOME, ResourceLocation.parse("forge:is_plains"));
        var config = ModConfig.SERVER;
        check("#forge:is_plains".equals(config.spawningBiomes.get()) && registry.getTag(tag).isPresent()
                        && plains.is(tag) && meadow.is(tag) && !ocean.is(tag), "Missing or incorrect Forge plains biome tag");
        var stone = new ItemStack(ModBlocks.STONE_NEST.get());
        var treat = new ItemStack(ModItems.HONEY_TREAT.get());
        for (String spec : List.of("#forge:is_plains", "#c:is_plains", "minecraft:plains")) {
            config.spawningBiomes.set(spec);
            var nest = (BeeSpawningRecipe) processor.processRecipe(spawning);
            check(nest.output.size() == 1 && MyriadRecipeGate.isMyriad(nest.output.get(0))
                            && nest.matches(stone, treat, plains, level) && nest.matches(stone, ItemStack.EMPTY, plains, level)
                            && nest.matches(stone, treat, meadow, level) == spec.startsWith("#")
                            && !nest.matches(stone, treat, ocean, level)
                            && !nest.matches(stone, new ItemStack(Items.STICK), plains, level)
                            && !nest.matches(new ItemStack(Items.STONE), treat, plains, level),
                    "PB12 nest ignored its biome, nest item or treat for " + spec);
        }
        var fish = (BeeFishingRecipe) processor.processRecipe(fishing);
        check(MyriadRecipeGate.isMyriad(fish.output) && Math.abs(fish.chance - 0.1) < 1.0e-7
                        && fish.biomes.size() == 9 && fish.matches(ocean.value(), level) && !fish.matches(plains.value(), level),
                "PB12 Myriad fishing probability or ocean restriction changed");
        config.fishingBiomes.set(List.of("ocean"));
        config.fishingChance.set(0.375);
        fish = (BeeFishingRecipe) processor.processRecipe(fishing);
        check(fish.chance == 0.375 && fish.biomes.equals(List.of("minecraft:ocean"))
                        && fish.matches(ocean.value(), level) && !fish.matches(plains.value(), level),
                "PB12 did not receive the resolved fishing biome ID and probability");
    }

    private static Recipe<?> source(ServerLevel level, ResourceLocation id) {
        var resource = id.withPath("recipes/" + id.getPath() + ".json");
        try (var reader = level.getServer().getResourceManager().openAsReader(resource)) {
            return RecipeManager.fromJson(id, JsonParser.parseReader(reader).getAsJsonObject(), ICondition.IContext.EMPTY);
        } catch (IOException failure) {
            throw new UncheckedIOException("Cannot read Myriad recipe " + id, failure);
        }
    }

    private static ResourceLocation id(String path) {
        return ResourceLocation.fromNamespaceAndPath("productivebees", path + "/myriadcreations");
    }

    private static void check(boolean passed, String detail) {
        if (!passed) throw new AssertionError(detail);
    }
}
