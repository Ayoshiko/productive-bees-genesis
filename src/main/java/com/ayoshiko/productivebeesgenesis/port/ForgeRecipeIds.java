package com.ayoshiko.productivebeesgenesis.port;

import com.google.common.collect.MapMaker;
import net.minecraft.resources.ResourceLocation;

import java.util.concurrent.ConcurrentMap;

/** Keeps Forge recipe IDs for the lifetime of each decoded instance. */
public final class ForgeRecipeIds {
    private static final ConcurrentMap<Object, ResourceLocation> IDS = new MapMaker().weakKeys().makeMap();

    private ForgeRecipeIds() {
    }

    public static void put(Object recipe, ResourceLocation id) {
        IDS.put(recipe, id);
    }

    public static ResourceLocation get(Object recipe, ResourceLocation fallback) {
        return IDS.getOrDefault(recipe, fallback);
    }
}
