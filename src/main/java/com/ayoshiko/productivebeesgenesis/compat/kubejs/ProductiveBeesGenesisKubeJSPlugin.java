package com.ayoshiko.productivebeesgenesis.compat.kubejs;

import com.ayoshiko.productivebeesgenesis.port.ForgeRecipeCodecs;
import com.ayoshiko.productivebeesgenesis.util.PBConstants;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.latvian.mods.kubejs.KubeJSPlugin;
import dev.latvian.mods.kubejs.bindings.event.ServerEvents;
import dev.latvian.mods.kubejs.recipe.RecipeJS;
import dev.latvian.mods.kubejs.recipe.RecipesEventJS;
import dev.latvian.mods.kubejs.script.BindingsEvent;
import dev.latvian.mods.kubejs.script.ScriptType;
import dev.latvian.mods.kubejs.script.data.DataPackEventJS;
import dev.latvian.mods.kubejs.server.KubeJSReloadListener;
import dev.latvian.mods.kubejs.util.ClassFilter;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraftforge.common.crafting.conditions.ICondition;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicReference;

/** KubeJS 6 / Minecraft 1.20.1 integration; loaded only by KubeJS discovery. */
public class ProductiveBeesGenesisKubeJSPlugin extends KubeJSPlugin {
    private record Pending(Map<ResourceLocation, JsonElement> recipes, Set<ResourceLocation> removed) {}

    // The Forge recipe context becomes available after virtual data generation. Associate each batch
    // with the exact KubeJS event so a cancelled reload cannot leak edits into the next one.
    private final Map<RecipesEventJS, Pending> pending = Collections.synchronizedMap(new WeakHashMap<>());

    @Override public void registerClasses(ScriptType type, ClassFilter filter) {
        filter.allow("com.ayoshiko.productivebeesgenesis.compat.kubejs");
    }

    @Override public void registerBindings(BindingsEvent event) {
        event.add("MYRIAD_CREATIONS", PBConstants.MYRIADCREATIONS_TYPE_STRING);
        event.add("PB_MOD_ID", PBConstants.PRODUCTIVE_BEES_MOD_ID);
        if (event.getType() == ScriptType.SERVER) {
            ServerEvents.HIGH_DATA.listenJava(ScriptType.SERVER, null, data -> {
                if (MyriadBeeEvents.REGISTER.hasListeners()) prepare((DataPackEventJS) data);
                return null;
            });
        }
    }

    @Override public void registerEvents() { MyriadBeeEvents.GROUP.register(); }

    private void prepare(DataPackEventJS data) {
        var batch = new Pending(new HashMap<>(), new HashSet<>());
        var result = MyriadBeeEvents.REGISTER.post(ScriptType.SERVER,
                new MyriadBeeRegisterEventJS(batch.recipes(), batch.removed()), (event, listener, failure) -> {
                    // KubeJS 6 logs a listener exception and can still return PASS. Do not apply the
                    // partial edits preceding the exception. Return it for the normal KubeJS error log.
                    batch.recipes().clear();
                    batch.removed().clear();
                    return failure;
                });
        if (result.error()) return;
        if (batch.recipes().isEmpty() && batch.removed().isEmpty()) return;
        batch.recipes().forEach((id, element) -> {
            var json = element.getAsJsonObject();
            // PB12 treats every non-"any" value as one tag. Make an actual reloadable biome tag for
            // individual IDs and lists. This also survives native PB recipe network synchronization.
            if (json.get("type").getAsString().equals("productivebees:bee_spawning")
                    && json.has("biomes") && json.get("biomes").isJsonArray()) {
                var tag = id.withPath("productivebeesgenesis/kubejs/" + id.getPath());
                var content = new JsonObject();
                content.addProperty("replace", true);
                content.add("values", json.get("biomes"));
                data.addJson(tag.withPath("tags/worldgen/biome/" + tag.getPath() + ".json"), content);
                json.addProperty("biomes", "#" + tag);
            }
        });
        // KubeJS 6 creates RecipesEventJS only when ServerEvents.recipes has listeners. This listener
        // is scoped to the script reload and only installed when Myriad has actual work to submit.
        var once = new AtomicReference<>(batch);
        ServerEvents.RECIPES.listenJava(ScriptType.SERVER, null, event -> {
            var current = once.getAndSet(null);
            if (current != null) pending.put((RecipesEventJS) event, current);
            return null;
        });
    }

    @Override public void injectRuntimeRecipes(RecipesEventJS event, RecipeManager manager,
            Map<ResourceLocation, Recipe<?>> recipesByName) {
        var batch = pending.remove(event);
        if (batch != null) apply(batch, recipesByName);
        // KubeJS bypasses RecipeManager.fromJson and may replace an original recipe with another
        // of the same ID. Only retain JSON for the exact instance that survived script processing.
        var sources = new IdentityHashMap<Recipe<?>, JsonObject>();
        for (var original : event.originalRecipes.values()) capture(original, recipesByName, sources);
        for (var added : event.addedRecipes) capture(added, recipesByName, sources);
        if (batch != null) batch.recipes().forEach((id, json) -> sources.put(recipesByName.get(id), json.getAsJsonObject()));
        ((ForgeRecipeCodecs.Sources) manager).productivebeesgenesis$replaceRecipeSources(sources);
    }

    private static void capture(RecipeJS wrapper, Map<ResourceLocation, Recipe<?>> byName,
            Map<Recipe<?>, JsonObject> sources) {
        var recipe = ((ForgeRecipeCodecs.CreatedRecipe) wrapper).productivebeesgenesis$createdRecipe();
        if (recipe == null || byName.get(recipe.getId()) != recipe || wrapper.json == null || !wrapper.json.has("type")) return;
        var serializer = BuiltInRegistries.RECIPE_SERIALIZER.getKey(recipe.getSerializer());
        if (serializer != null && serializer.toString().equals(wrapper.json.get("type").getAsString())) {
            sources.put(recipe, wrapper.json);
        }
    }

    private static void apply(Pending batch, Map<ResourceLocation, Recipe<?>> recipesByName) {
        var context = KubeJSReloadListener.recipeContext instanceof ICondition.IContext current
                ? current : ICondition.IContext.EMPTY;
        Map<ResourceLocation, Recipe<?>> parsed = new HashMap<>();
        // Validate every addition before changing the live map; failed parsing cannot partly apply removals.
        batch.recipes().forEach((id, element) -> {
            var json = element.getAsJsonObject();
            if (json.get("type").getAsString().equals("productivebees:bee_fishing")) {
                json.add("biomes", MyriadBeeJsonSerializer.fishingBiomes(json.getAsJsonArray("biomes"),
                        tag -> context.getTag(TagKey.create(Registries.BIOME, tag)).stream()
                                .map(holder -> holder.unwrapKey().orElseThrow().location().toString()).toList()));
            }
            Recipe<?> recipe = RecipeManager.fromJson(id, json, context);
            if (recipe == null) throw new IllegalArgumentException("Recipe serializer returned null for " + id);
            parsed.put(id, recipe);
        });
        batch.removed().forEach(recipesByName::remove);
        recipesByName.putAll(parsed);
    }
}
