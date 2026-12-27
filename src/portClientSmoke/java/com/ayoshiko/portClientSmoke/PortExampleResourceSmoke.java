package com.ayoshiko.portClientSmoke;

import com.ayoshiko.productivebeesgenesis.authoring.BeeDesignerDocument;
import com.ayoshiko.productivebeesgenesis.authoring.BeeDesignerEggs;
import com.ayoshiko.productivebeesgenesis.authoring.BeeDesignerIdentity;
import com.ayoshiko.productivebeesgenesis.util.PbDataComponents;
import com.google.gson.JsonParser;
import cy.jdkdigital.productivebees.common.item.CombBlockItem;
import cy.jdkdigital.productivebees.common.item.Honeycomb;
import cy.jdkdigital.productivebees.init.ModEntities;
import cy.jdkdigital.productivebees.init.ModItems;
import cy.jdkdigital.productivebees.setup.BeeReloadListener;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fml.ModList;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;

/** Mount both exported packs and compare actual synced recipes, display names, tints and textures. */
final class PortExampleResourceSmoke {
    private static final ResourceLocation OLD = ResourceLocation.parse("genesis_port_smoke:legacy_energy");
    private static final ResourceLocation CURRENT = ResourceLocation.parse("example:energy");
    private static final List<String> PACKS = List.of("core", "optional");
    private static final Set<String> CORE = Set.of("pb_copper", "pb_redstone", "pb_tag", "pb_water", "energy", "energy_comb",
            "copper_energy", "copper_energy_comb", "hydrogen", "combined", "mixed", "mixed_essence", "mixed_tag",
            "container_energy", "container_hydrogen", "container_water");
    private static final Map<String, List<String>> OPTIONAL = Map.of(
            "ae2", List.of("ae_key", "container_ae_key"), "ae2lt", List.of("lightning", "lightning_comb", "lightning_ehv", "lightning_ehv_comb"),
            "ars_nouveau", List.of("source", "source_comb"), "industrialforegoingsouls", List.of("soul", "soul_comb"),
            "pneumaticcraft", List.of("air", "air_comb"), "projecte", List.of("emc", "emc_comb"));

    private PortExampleResourceSmoke() {}

    static CompletableFuture<Void> mount(Minecraft client, String world) throws IOException {
        Path input = client.gameDirectory.toPath().resolve("designer-examples");
        Path resourcepacks = Files.createDirectories(client.getResourcePackDirectory());
        Path saves = Files.createDirectories(client.getLevelSource().getBaseDir());
        Path datapacks = Files.createDirectory(Files.createDirectory(saves.resolve(world)).resolve("datapacks"));
        // A separate fixture pack keeps the exported archives byte-for-byte intact and exercises the real reload listener.
        Path alias = Files.createDirectory(datapacks.resolve("pbg-identity-smoke"));
        Files.writeString(alias.resolve("pack.mcmeta"), """
                {"pack":{"pack_format":15,"description":"PB12 legacy item test"}}
                """);
        Path definitions = Files.createDirectories(alias.resolve("data/genesis_port_smoke/productivebees"));
        Files.writeString(definitions.resolve("legacy_energy.json"), """
                {"primaryColor":"#010203","secondaryColor":"#040506","createComb":false,
                 "flowerItem":"minecraft:redstone","pbg_migrated_to":"example:energy"}
                """);
        for (String variant : PACKS) {
            String resources = filename(variant, "resourcepack");
            String data = filename(variant, "datapack");
            Files.copy(input.resolve(resources), resourcepacks.resolve(resources));
            Files.copy(input.resolve(data), datapacks.resolve(data));
        }
        var repository = client.getResourcePackRepository();
        repository.reload();
        for (String variant : PACKS) {
            String id = "file/" + filename(variant, "resourcepack");
            check(repository.addPack(id), "Could not enable " + id);
        }
        return client.reloadResourcePacks();
    }

    private static String filename(String variant, String type) {
        return "resource-bees-forge-1.20.1-" + variant + "-" + type + ".zip";
    }

    static void verify(Minecraft client, Map<String, Object> evidence) throws IOException {
        String activeLanguage = client.getLanguageManager().getSelected();
        var enabled = new TreeSet<>(CORE);
        var disabled = new TreeSet<String>();
        OPTIONAL.forEach((mod, ids) -> (ModList.get().isLoaded(mod) ? enabled : disabled).addAll(ids));
        Set<String> actual = BeeReloadListener.INSTANCE.getData().keySet().stream().filter(id -> id.startsWith("example:"))
                .map(id -> id.substring("example:".length())).collect(Collectors.toSet());
        check(actual.equals(enabled), "Unexpected example bee types on client: " + actual + ", expected " + enabled);
        var manager = client.level.getRecipeManager();
        var allEggs = manager.getRecipes().stream().map(recipe -> recipe.getId().toString())
                .filter(id -> id.startsWith("example:acquisition/"))
                .map(id -> id.substring("example:acquisition/".length())).collect(Collectors.toSet());
        check(allEggs.equals(enabled), "Disabled or missing example eggs on client: " + allEggs);
        var all = new TreeSet<>(enabled);
        all.addAll(disabled);
        var english = translations(client, "en_us", all);
        var chinese = translations(client, "zh_cn", all);
        var expected = activeLanguage.equals("zh_cn") ? chinese : english;
        var details = new TreeMap<String, Object>();
        evidence.put("language", activeLanguage);
        evidence.put("disabledExamples", disabled);
        evidence.put("activeExamples", details);
        verifyLegacyItems(client, evidence);
        for (String path : enabled) {
            String id = "example:" + path;
            String name = expected.get(path);
            check(name.equals(I18n.get(BeeDesignerDocument.translationKey(id))), "Unexpected active language for " + id);
            var bee = ModEntities.CONFIGURABLE_BEE.get().create(client.level);
            check(bee != null, "Missing PB12 entity for " + id);
            bee.setBeeType(id);
            String entityName = bee.getName().getString();
            var texture = client.getEntityRenderDispatcher().getRenderer(bee).getTextureLocation(bee);
            check(name.equals(entityName) && client.getResourceManager().getResource(texture).isPresent(),
                    "Missing entity texture or name: " + id + " " + entityName + " " + texture);
            var eggRecipe = manager.byKey(ResourceLocation.parse("example:acquisition/" + path)).orElseThrow();
            var egg = eggRecipe.getResultItem(client.level.registryAccess());
            var tag = egg.getTagElement("EntityTag");
            var hover = egg.getHoverName().getString();
            check(egg.is(ModItems.CONFIGURABLE_SPAWN_EGG.get()) && tag != null && id.equals(tag.getString("type")) && hover.contains(name),
                    "Example egg NBT or display name mismatch: " + id + " " + hover);
            var model = client.getItemRenderer().getModel(egg, client.level, client.player, 0);
            check(model != client.getModelManager().getMissingModel(), "Missing model for " + id);
            var data = bee.getNBTData();
            int primary = client.getItemColors().getColor(egg, 0) & 0xffffff;
            int secondary = client.getItemColors().getColor(egg, 1) & 0xffffff;
            check(primary == data.getInt("primaryColor") && secondary == data.getInt("secondaryColor"),
                    "Example egg lost PB12 primary or secondary tint: " + id + " " + primary + ", " + secondary);
            details.put(id, Map.of("entity", entityName, "egg", hover, "texture", texture.toString(),
                    "primary", primary, "secondary", secondary));
        }
    }

    private static void verifyLegacyItems(Minecraft client, Map<String, Object> evidence) {
        var old = BeeReloadListener.INSTANCE.getData(OLD.toString());
        var current = BeeReloadListener.INSTANCE.getData(CURRENT.toString());
        check(old != null && current != null && old.getInt("primaryColor") != current.getInt("primaryColor")
                && CURRENT.equals(BeeDesignerIdentity.resolve(OLD)), "The client did not load the independent alias fixture");
        var egg = BeeDesignerEggs.egg(OLD.toString());
        var comb = new ItemStack(ModItems.CONFIGURABLE_HONEYCOMB.get());
        var block = new ItemStack(ModItems.CONFIGURABLE_COMB_BLOCK.get());
        PbDataComponents.setBeeType(comb, OLD);
        PbDataComponents.setBeeType(block, OLD);
        int color = current.getInt("primaryColor");
        check((client.getItemColors().getColor(egg, 0) & 0xffffff) == color
                        && (client.getItemColors().getColor(egg, 1) & 0xffffff) == current.getInt("secondaryColor")
                        && ((Honeycomb) comb.getItem()).getColor(comb, 0) == color && CombBlockItem.getColor(block) == color,
                "A held PB12 item still used the old palette");
        for (var stack : List.of(egg, comb, block)) {
            var canonical = stack.copy();
            PbDataComponents.setBeeType(canonical, CURRENT);
            check(stack.getHoverName().getString().equals(canonical.getHoverName().getString())
                            && OLD.equals(PbDataComponents.rawBeeType(stack)) && CURRENT.equals(PbDataComponents.getBeeType(stack)),
                    "Item rendering lost the current name or mutated the stored alias: " + stack);
        }
        evidence.put("legacyItems", Map.of("from", OLD.toString(), "to", CURRENT.toString(), "primary", color,
                "egg", egg.getHoverName().getString(), "comb", comb.getHoverName().getString(), "block", block.getHoverName().getString()));
    }

    private static Map<String, String> translations(Minecraft client, String language, Set<String> all) throws IOException {
        var path = ResourceLocation.parse("productivebees:lang/" + language + ".json");
        var resources = client.getResourceManager().getResourceStack(path);
        Map<String, String> result = new LinkedHashMap<>();
        for (String variant : PACKS) {
            String id = "file/" + filename(variant, "resourcepack");
            var resource = resources.stream().filter(entry -> entry.sourcePackId().equals(id)).findFirst()
                    .orElseThrow(() -> new AssertionError("Language resource " + path + " missing from " + id));
            try (var reader = resource.openAsReader()) {
                var names = JsonParser.parseReader(reader).getAsJsonObject();
                for (String bee : all) {
                    if (variant.equals("core") != CORE.contains(bee)) continue;
                    var key = BeeDesignerDocument.translationKey("example:" + bee);
                    check(names.has(key) && !names.get(key).getAsString().isBlank(), "Missing " + language + " name for " + bee);
                    result.put(bee, names.get(key).getAsString());
                }
            }
        }
        return result;
    }

    private static void check(boolean condition, String detail) {
        if (!condition) throw new AssertionError(detail);
    }
}
