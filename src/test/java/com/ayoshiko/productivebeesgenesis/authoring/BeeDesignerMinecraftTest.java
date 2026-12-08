package com.ayoshiko.productivebeesgenesis.authoring;

import com.ayoshiko.productivebeesgenesis.resource.ResourceCentrifugeRecipe;
import com.ayoshiko.productivebeesgenesis.resource.ResourceRuntime;
import com.ayoshiko.productivebeesgenesis.util.PbDataComponents;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.RandomSource;
import net.minecraft.util.profiling.InactiveProfiler;
import net.minecraft.world.scores.Scoreboard;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.level.Level;
import cy.jdkdigital.productivebees.common.entity.bee.ConfigurableBee;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.neoforge.fluids.FluidStack;
import cy.jdkdigital.productivebees.common.recipe.AdvancedBeehiveRecipe;
import cy.jdkdigital.productivebees.common.recipe.CentrifugeRecipe;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.AfterAll;
import net.neoforged.fml.config.ConfigTracker;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.HashMap;
import cy.jdkdigital.productivebees.setup.BeeReloadListener;
import cy.jdkdigital.productivebees.util.BeeCreator;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import java.util.zip.ZipEntry;
import net.minecraft.server.MinecraftServer;
import static org.mockito.Mockito.*;

import static org.junit.jupiter.api.Assertions.*;

@Tag("minecraft")
class BeeDesignerMinecraftTest {
	@Test
	void identityRenameKeepsStableRecipesComponentsAndOriginalCompatibilityPath() {
		JsonObject original = BeeDesignerDocument.create("test:old_bee");
		String recipe = BeeDesignerDocument.addRecipe(original, "minecraft:crafting_shaped");
		JsonArray custom = new JsonArray();
		custom.add("test:old_bee");
		original.add("custom_extension", custom);
		original.addProperty("baseline", BeeDesignerDocument.fingerprint(original));
		String before = original.toString();
		JsonObject renamed = BeeDesignerIdentity.rename(original, "test:new_bee");
		assertEquals(original.get("baseline"), renamed.get("baseline"));
		assertEquals(custom, renamed.get("custom_extension"));
		assertEquals(original.getAsJsonObject("recipes").keySet(), renamed.getAsJsonObject("recipes").keySet());
		assertEquals("test:new_bee", BeeDesignerEggs.bee(renamed.getAsJsonObject("recipes").getAsJsonObject(recipe).getAsJsonObject("result")).toString());
		JsonObject second = BeeDesignerIdentity.rename(renamed, "test:final_bee");
		assertEquals(1, second.getAsJsonObject(BeeDesignerIdentity.ALIASES).size());
		assertEquals("test:old_bee", second.getAsJsonObject(BeeDesignerIdentity.ALIASES).get("test:old_bee").getAsString());
		Map<String, String> files = BeeDesignerCompiler.files(Map.of("test:final_bee", second.toString()));
		assertEquals("test:final_bee", JsonParser.parseString(files.get("data/test/productivebees/old_bee.json"))
				.getAsJsonObject().get(BeeDesignerIdentity.TARGET).getAsString());
		assertFalse(JsonParser.parseString(files.get("data/productivebeesgenesis/bee_designer/index.json"))
				.getAsJsonObject().getAsJsonObject("test:final_bee").has(BeeDesignerIdentity.MIGRATION));
		assertEquals(before, original.toString());
		assertFalse(BeeDesignerDocument.copyAs(second, "test:copy_bee").has(BeeDesignerIdentity.ALIASES));
	}

	@Test
	void resourceLocationIdentityOperationsPreserveOriginalWithoutMigrations() {
		var previous = BeeReloadListener.INSTANCE.getData();
		ResourceLocation available = ResourceLocation.parse("test:available");
		ResourceLocation unaliased = ResourceLocation.parse("test:unaliased");
		try {
			BeeReloadListener.INSTANCE.setData(Map.of(available, new CompoundTag()));
			BeeDesignerIdentity.generation();
			assertSame(unaliased, BeeDesignerIdentity.resolve(unaliased));
			assertSame(unaliased, BeeDesignerIdentity.migrate(unaliased));
		} finally {
			BeeReloadListener.INSTANCE.setData(previous);
			BeeDesignerIdentity.generation();
		}
	}

	@Test
	void invalidIdentityOnlyIsolatesItsOwnBeeAndRetainsOriginalData() {
		var previous = BeeReloadListener.INSTANCE.getData();
		ResourceLocation healthy = ResourceLocation.parse("test:healthy");
		ResourceLocation legacy = ResourceLocation.parse("test:legacy");
		ResourceLocation missing = ResourceLocation.parse("test:missing");
		ResourceLocation cycle = ResourceLocation.parse("test:cycle");
		CompoundTag alias = new CompoundTag();
		alias.putString(BeeDesignerIdentity.TARGET, healthy.toString());
		CompoundTag broken = new CompoundTag();
		broken.putString(BeeDesignerIdentity.TARGET, "test:unavailable");
		CompoundTag cyclic = new CompoundTag();
		cyclic.putString(BeeDesignerIdentity.TARGET, cycle.toString());
		CompoundTag bee = new CompoundTag();
		bee.putString("id", "productivebees:configurable_bee");
		bee.putString("type", missing.toString());
		CustomData original = CustomData.of(bee);
		try {
			BeeReloadListener.INSTANCE.setData(Map.of(healthy, new CompoundTag(), legacy, alias,
					missing, broken, cycle, cyclic));
			assertEquals(healthy, BeeDesignerIdentity.resolve(legacy));
			assertEquals(healthy, BeeDesignerIdentity.resolve(healthy));
			assertThrows(IllegalStateException.class, () -> BeeDesignerIdentity.resolve(missing));
			assertThrows(IllegalStateException.class, () -> BeeDesignerIdentity.resolve(cycle));
			assertTrue(BeeDesignerIdentity.isAlias(missing));
			BeeReloadListener.INSTANCE.setData(Map.of(missing, broken));
			assertTrue(BeeDesignerIdentity.hasMigrations());
			assertSame(original, BeeDesignerIdentity.migrateCustomData(original));
			assertEquals(bee, original.copyTag());
			ItemStack stored = new ItemStack(Items.DIAMOND, 2);
			stored.set(PbDataComponents.beeType(), missing);
			stored.set(DataComponents.ENTITY_DATA, original);
			CompoundTag encoded = (CompoundTag) stored.save(REGISTRIES);
			ItemStack restored = ItemStack.parse(REGISTRIES, encoded).orElseThrow();
			assertEquals(2, restored.getCount());
			assertEquals(missing, restored.get(PbDataComponents.beeType()));
			assertEquals(bee, restored.get(DataComponents.ENTITY_DATA).copyTag());
			assertEquals(encoded, restored.save(REGISTRIES));
			assertThrows(IllegalStateException.class, () -> BeeDesignerIdentity.resolve(restored.get(PbDataComponents.beeType())));
		} finally {
			BeeReloadListener.INSTANCE.setData(previous);
		}
	}

	@Test
	void invalidIdentityEntityKeepsMetadataAndSavedBeeWhileOnlyItsTickIsHeld() throws ReflectiveOperationException {
		var previous = BeeReloadListener.INSTANCE.getData();
		var old = ResourceLocation.parse("test:held_entity_old");
		var next = ResourceLocation.parse("test:held_entity_new");
		var healthy = ResourceLocation.parse("test:healthy_entity");
		var definition = BeeDesignerDocument.create(old.toString()).getAsJsonObject("definition");
		var retained = BeeCreator.create(old, definition);
		retained.putString(BeeDesignerIdentity.TARGET, next.toString());
		var healthyDefinition = BeeCreator.create(healthy, definition);
		var level = mock(Level.class);
		var random = RandomSource.create(20261124L);
		var randomField = Level.class.getField("random");
		randomField.setAccessible(true);
		randomField.set(level, random);
		when(level.getRandom()).thenReturn(random);
		when(level.getProfilerSupplier()).thenReturn(() -> InactiveProfiler.INSTANCE);
		when(level.getProfiler()).thenReturn(InactiveProfiler.INSTANCE);
		when(level.getScoreboard()).thenReturn(new Scoreboard());
		when(level.dimension()).thenReturn(Level.OVERWORLD);
		when(level.registryAccess()).thenReturn(REGISTRIES);
		when(level.enabledFeatures()).thenReturn(FeatureFlags.DEFAULT_FLAGS);
		assertSame(random, level.random);
		assertFalse(level.isClientSide);
		EntityType<?> entityType = BuiltInRegistries.ENTITY_TYPE.get(ResourceLocation.parse("productivebees:configurable_bee"));
		try {
			BeeReloadListener.INSTANCE.setData(Map.of(old, retained, healthy, healthyDefinition));
			var bee = (ConfigurableBee) entityType.create(level);
			bee.setBeeType(old.toString());
			bee.setAge(-300);
			bee.internalSetHasNectar(true);
			bee.setHasConverted(true);
			bee.breathCollectionCooldown = 37;
			bee.setCustomName(Component.literal("保管中的原蜜蜂"));
			var identity = bee.getUUID();
			assertEquals(retained, bee.getNBTData());
			assertEquals("held_entity_old", bee.getBeeName());
			assertTrue(bee.getDimensions(Pose.STANDING).width() > 0);
			assertThrows(IllegalStateException.class, bee::getBeeType);
			var saved = new CompoundTag();
			bee.saveWithoutId(saved);
			assertEquals(old.toString(), saved.getString("type"));
			var restored = (ConfigurableBee) entityType.create(level);
			restored.load(saved.copy());
			assertEquals(identity, restored.getUUID());
			assertEquals(-300, restored.getAge());
			assertTrue(restored.hasNectar());
			assertTrue(restored.hasConverted());
			assertEquals(37, restored.breathCollectionCooldown);
			assertEquals("保管中的原蜜蜂", restored.getCustomName().getString());
			assertEquals(retained, restored.getNBTData());
			assertThrows(IllegalStateException.class, restored::getBeeType);
			int ticks = restored.tickCount;
			restored.tick();
			assertEquals(ticks, restored.tickCount);
			var held = new CompoundTag();
			restored.saveWithoutId(held);
			assertEquals(old.toString(), held.getString("type"));
			assertEquals(saved.get("Age"), held.get("Age"));
			assertEquals(saved.get("HasNectar"), held.get("HasNectar"));
			assertEquals(saved.get("HasConverted"), held.get("HasConverted"));
			var normal = (ConfigurableBee) entityType.create(level);
			normal.setBeeType(healthy.toString());
			assertEquals(healthy, normal.getBeeType());
			assertEquals(healthyDefinition, normal.getNBTData());
			var normalSaved = new CompoundTag();
			normal.saveWithoutId(normalSaved);
			assertEquals(healthy.toString(), normalSaved.getString("type"));
			var available = BeeCreator.create(next, definition);
			BeeReloadListener.INSTANCE.setData(Map.of(old, retained, next, available, healthy, healthyDefinition));
			assertEquals(next, restored.getBeeType());
			assertEquals(available, restored.getNBTData());
			var migrated = new CompoundTag();
			restored.saveWithoutId(migrated);
			assertEquals(next.toString(), migrated.getString("type"));
			assertEquals(identity, restored.getUUID());
			assertEquals(-300, restored.getAge());
			assertTrue(restored.hasNectar());
			assertTrue(restored.hasConverted());
			assertEquals(37, restored.breathCollectionCooldown);
		} finally {
			BeeReloadListener.INSTANCE.setData(previous);
			BeeDesignerIdentity.generation();
		}
	}

	@Test
	void exportedNameMatchesPbForIdsContainingBeeSuffixAndRejectsCollisions() {
		JsonObject document = BeeDesignerDocument.create("test:test_bee");
		document.getAsJsonObject("names").addProperty("zh_cn", "名称验收蜂");
		String pbName = cy.jdkdigital.productivebees.common.entity.bee.ProductiveBee.getBeeName(ResourceLocation.parse("test:test_bee"));
		String key = "entity.productivebees." + pbName + "_bee";
		assertEquals(key, BeeDesignerDocument.translationKey("test:test_bee"));
		var files = BeeDesignerCompiler.files(Map.of("test:test_bee", document.toString()));
		assertEquals("名称验收蜂", JsonParser.parseString(files.get("assets/productivebees/lang/zh_cn.json"))
				.getAsJsonObject().get(key).getAsString());
		JsonObject duplicate = BeeDesignerDocument.create("other:test");
		assertThrows(IllegalArgumentException.class, () -> BeeDesignerCompiler.files(Map.of(
				"test:test_bee", document.toString(), "other:test", duplicate.toString())));
	}

	@Test
	void myriadRecipeProjectPreservesConfigDefinitionAndRejectsAttributeEdits() {
		JsonObject original = BeeDesignerDocument.create("productivebees:myriadcreations");
		original.addProperty("definition_path", "productivebees:myriadcreations");
		BeeDesignerMyriad.prepareRecipes(original);
		JsonObject edited = original.deepCopy();
		String recipe = BeeDesignerDocument.addRecipe(edited, "productivebees:bee_conversion");
		BeeDesignerMyriad.validateRecipes(original, edited);
		var files = BeeDesignerCompiler.files(Map.of("productivebees:myriadcreations", edited.toString()));
		assertFalse(files.keySet().stream().anyMatch(path -> path.contains("/productivebees/myriadcreations.json")));
		assertTrue(edited.getAsJsonObject("recipes").getAsJsonObject(recipe).get(BeeDesignerMyriad.CUSTOM_RECIPE).getAsBoolean());
		JsonObject copy = BeeDesignerDocument.copyAs(edited, "test:myriad_copy");
		assertFalse(copy.has(BeeDesignerMyriad.RECIPES_ONLY));
		assertTrue(copy.getAsJsonObject("recipes").asMap().values().stream().allMatch(value -> !value.getAsJsonObject().has(BeeDesignerMyriad.CUSTOM_RECIPE)));
		edited.getAsJsonObject("definition").addProperty("attack", 45);
		assertThrows(IllegalArgumentException.class, () -> BeeDesignerMyriad.validateRecipes(original, edited));
	}

	@Test
	void bottlerEggRecipeRoundTripsAndCopiesFullBeeIdentity() {
		JsonObject document = BeeDesignerDocument.create("test:mixed");
		String id = BeeDesignerDocument.addRecipe(document, "productivebees:bottler");
		JsonObject source = document.getAsJsonObject("recipes").getAsJsonObject(id);
		var recipe = (cy.jdkdigital.productivebees.common.recipe.BottlerRecipe) Recipe.CODEC.parse(
				REGISTRIES.createSerializationContext(JsonOps.INSTANCE), source).getOrThrow();
		assertEquals(ResourceLocation.parse("test:mixed"), BeeDesignerEggs.bee(recipe.result));
		assertTrue(recipe.matches(new FluidStack(Fluids.WATER, 250), new ItemStack(Items.HONEY_BOTTLE)));
		assertFalse(recipe.matches(new FluidStack(Fluids.WATER, 249), new ItemStack(Items.HONEY_BOTTLE)));
		assertTrue(BeeDesignerReader.belongs(source, "test:mixed"));
		JsonObject copy = BeeDesignerDocument.copyAs(document, "test:bottler_copy");
		JsonObject copied = copy.getAsJsonObject("recipes").asMap().values().iterator().next().getAsJsonObject();
		assertTrue(BeeDesignerReader.belongs(copied, "test:bottler_copy"));
		assertFalse(BeeDesignerReader.belongs(copied, "test:mixed"));
	}

	@Test
	void myriadExtraRecipesKeepOwnershipAcrossPortableAndKubeJsExports(@TempDir Path directory) throws IOException {
		JsonObject document = BeeDesignerDocument.create("productivebees:myriadcreations");
		String builtin = BeeDesignerDocument.addRecipe(document, "productivebees:bee_fishing");
		document.getAsJsonObject("recipes").getAsJsonObject(builtin).addProperty(BeeDesignerMyriad.CUSTOM_RECIPE, false);
		BeeDesignerMyriad.prepareRecipes(document);
		assertFalse(document.getAsJsonObject("recipes").has(builtin));
		String extra = BeeDesignerDocument.addRecipe(document, "productivebees:bee_breeding");
		var sources = Map.of("productivebees:myriadcreations", document.toString());
		var files = BeeDesignerCompiler.files(sources);
		assertFalse(files.keySet().stream().anyMatch(path -> path.contains("/productivebees/myriadcreations.json")));
		JsonObject indexed = JsonParser.parseString(files.get("data/productivebeesgenesis/bee_designer/index.json"))
				.getAsJsonObject().getAsJsonObject("productivebees:myriadcreations");
		assertTrue(BeeDesignerMyriad.customRecipe(indexed.getAsJsonObject("recipes").getAsJsonObject(extra)));
		var bundle = BeeDesignerArchive.kubeJsFiles(document);
		assertTrue(bundle.values().stream().anyMatch(value -> value.contains(BeeDesignerMyriad.CUSTOM_RECIPE)));
		Path archive = BeeDesignerCollection.export(directory, sources, BeeDesignerCredits.empty());
		JsonObject restored = JsonParser.parseString(BeeDesignerArchive.read(archive).get("productivebees:myriadcreations")).getAsJsonObject();
		assertTrue(BeeDesignerMyriad.recipesOnly(restored));
		assertTrue(BeeDesignerMyriad.customRecipe(restored.getAsJsonObject("recipes").getAsJsonObject(extra)));
		assertEquals(document.get("definition"), restored.get("definition"));
	}

	@Test
	void overlappingReloadFailureStaysBlockedUntilANewSuccessfulReload() {
		MinecraftServer server = mock(MinecraftServer.class);
		ResourceRuntime.beginReload(server);
		ResourceRuntime.beginReload(server);
		ResourceRuntime.finishReload(server, false);
		ResourceRuntime.finishReload(server, true);
		assertTrue(ResourceRuntime.reloadBlocked(server));
		assertThrows(IllegalStateException.class, () -> BeeDesignerReader.snapshot(server, ResourceLocation.parse("test:active")));
		ResourceRuntime.beginReload(server);
		assertTrue(ResourceRuntime.reloadBlocked(server));
		ResourceRuntime.finishReload(server, true);
		assertFalse(ResourceRuntime.reloadBlocked(server));
		ResourceRuntime.stopped(new net.neoforged.neoforge.event.server.ServerStoppedEvent(server));
	}
	@Test
	void kubeJsBundlePreservesDefinitionsNamesComponentsAndStableRecipes(@TempDir Path directory) throws IOException {
		JsonObject original = BeeDesignerDocument.create("test:kubejs");
		original.addProperty("definition_path", "test:recipe/kubejs");
		String recipeId = BeeDesignerDocument.addRecipe(original, "minecraft:crafting_shapeless");
		JsonObject recipe = original.getAsJsonObject("recipes").getAsJsonObject(recipeId);
		recipe.addProperty("__proto__", "kept as data");
		recipe.addProperty("description", "line\u2028separator");
		String before = original.toString();
		Map<String, String> files = BeeDesignerArchive.kubeJsFiles(original);
		assertTrue(files.containsKey("kubejs/data/test/productivebees/recipe/kubejs.json"));
		assertTrue(files.containsKey("kubejs/assets/productivebees/lang/zh_cn.json"));
		String script = files.get("kubejs/server_scripts/bee_designer/test/kubejs.js");
		assertTrue(script.contains("event.custom(JSON.parse("));
		assertTrue(script.contains(recipeId));
		assertFalse(script.contains("\u2028"));
		assertFalse(files.keySet().stream().anyMatch(path -> path.startsWith("kubejs/data/test/recipe/")));
		assertEquals(before, original.toString());
		Path archive = BeeDesignerArchive.exportKubeJs(directory, original);
		assertEquals(original, JsonParser.parseString(BeeDesignerArchive.read(archive).get("test:kubejs")));
	}
	@Test
	void exportsAdditionalLocalesAndRejectsUnsafeLanguagePaths() {
		JsonObject document = BeeDesignerDocument.create("test:localized");
		document.addProperty("definition_path", "test:localized");
		document.getAsJsonObject("names").addProperty("ja_jp", "ミツバチ");
		document.getAsJsonObject("names").addProperty("de_de", "Biene");
		document.getAsJsonObject("names").addProperty("tok", "pipi");
		var files = BeeDesignerCompiler.files(Map.of("test:localized", document.toString()));
		assertEquals("ミツバチ", JsonParser.parseString(files.get("assets/productivebees/lang/ja_jp.json"))
				.getAsJsonObject().get("entity.productivebees.localized_bee").getAsString());
		assertTrue(files.containsKey("assets/productivebees/lang/de_de.json"));
		assertTrue(files.containsKey("assets/productivebees/lang/tok.json"));
		document.getAsJsonObject("names").addProperty("../bad", "unsafe");
		assertThrows(IllegalArgumentException.class, () -> BeeDesignerCompiler.files(Map.of("test:localized", document.toString())));
		document.getAsJsonObject("names").remove("../bad");
		document.getAsJsonObject("names").addProperty("ja_jp", "%s");
		assertThrows(IllegalArgumentException.class, () -> BeeDesignerCompiler.files(Map.of("test:localized", document.toString())));
	}

	private static final RegistryAccess REGISTRIES = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
	private static Map<ResourceLocation, net.minecraft.nbt.CompoundTag> previousBees;

	@BeforeAll
	static void loadConfigs() {
		ConfigTracker.INSTANCE.loadDefaultServerConfigs();
		previousBees = new HashMap<>(BeeReloadListener.INSTANCE.getData());
		var bees = new HashMap<>(previousBees);
		var id = ResourceLocation.parse("test:mixed");
		bees.put(id, BeeCreator.create(id, BeeDesignerDocument.create(id.toString()).getAsJsonObject("definition")));
		BeeReloadListener.INSTANCE.setData(bees);
	}

	@AfterAll
	static void unloadConfigs() {
		ConfigTracker.INSTANCE.unloadConfigs(net.neoforged.fml.config.ModConfig.Type.SERVER);
		BeeReloadListener.INSTANCE.setData(previousBees);
	}

	@Test
	void pbAppearanceAndBehaviorFieldsSurviveExportAndRejectInvalidValues() {
		MinecraftServer server = mock(MinecraftServer.class);
		when(server.registryAccess()).thenReturn(REGISTRIES.freeze());
		JsonObject document = BeeDesignerDocument.create("test:pb_fields");
		JsonObject definition = document.getAsJsonObject("definition");
		definition.addProperty("tertiaryColor", "#123456");
		definition.addProperty("colorCycle", true);
		definition.addProperty("useGlowLayer", true);
		definition.addProperty("pollinatedSize", 1.75);
		definition.addProperty("attackResponse", "fire");
		JsonArray immunity = new JsonArray();
		immunity.add("inFire");
		definition.add("invulnerability", immunity);
		definition.addProperty("breedingItem", "#minecraft:flowers");
		assertDoesNotThrow(() -> BeeDesignerCompiler.validate(document, server));
		var data = BeeCreator.create(ResourceLocation.parse("test:pb_fields"), definition);
		assertEquals(0xFF123456, data.getInt("tertiaryColor"));
		assertEquals(1.75F, data.getFloat("pollinatedSize"));
		assertTrue(data.getBoolean("colorCycle"));
		assertTrue(data.getBoolean("useGlowLayer"));
		assertEquals("fire", data.getString("attackResponse"));
		assertEquals("inFire", data.getList("invulnerability", net.minecraft.nbt.Tag.TAG_STRING).getString(0));
		var files = BeeDesignerCompiler.files(Map.of("test:pb_fields", document.toString()));
		assertEquals(definition, JsonParser.parseString(files.get("data/test/productivebees/pb_fields.json")));
		definition.addProperty("breedingItem", "");
		assertDoesNotThrow(() -> BeeDesignerCompiler.validate(document, server));
		definition.addProperty("pollinatedSize", 0);
		assertThrows(IllegalArgumentException.class, () -> BeeDesignerCompiler.validate(document, server));
		definition.addProperty("pollinatedSize", 1);
		definition.addProperty("colorCycle", "yes");
		assertThrows(IllegalArgumentException.class, () -> BeeDesignerCompiler.validate(document, server));
		definition.addProperty("colorCycle", true);
		immunity.add(new JsonObject());
		assertThrows(IllegalArgumentException.class, () -> BeeDesignerCompiler.validate(document, server));
	}

	@Test
	void removedRecipesAreDisabledBySameIdWithoutRemovingBeeIdentity() {
		JsonObject document = BeeDesignerDocument.create("test:designer");
		document.addProperty("definition_path", "test:designer");
		document.add("disabled_recipes", JsonParser.parseString("[\"test:old_output\"]"));
		var files = BeeDesignerCompiler.files(Map.of("test:designer", document.toString()));
		assertTrue(files.containsKey("data/test/productivebees/designer.json"));
		assertEquals("neoforge:false", JsonParser.parseString(files.get("data/test/recipe/old_output.json"))
				.getAsJsonObject().getAsJsonArray("neoforge:conditions").get(0).getAsJsonObject().get("type").getAsString());
	}

	@Test
	void networkBudgetUsesUtf8BytesRatherThanCharacterCount() {
		String withinBudget = "a".repeat(BeeDesignerProtocol.MAX_BYTES);
		assertDoesNotThrow(() -> BeeDesignerProtocol.checkSize(withinBudget));
		assertThrows(IllegalArgumentException.class, () -> BeeDesignerProtocol.checkSize(withinBudget + "a"));
		String multiByte = "\u4e2d".repeat(10000);
		assertEquals(30000, multiByte.getBytes(StandardCharsets.UTF_8).length);
		assertThrows(IllegalArgumentException.class, () -> BeeDesignerProtocol.checkSize(multiByte));
	}

	@Test
	void pathsCannotEscapeManagedPackAndDuplicateOutputOwnershipIsRejected() {
		JsonObject document = BeeDesignerDocument.create("test:designer");
		document.addProperty("definition_path", "test:../designer");
		assertThrows(IllegalArgumentException.class, () -> BeeDesignerCompiler.files(Map.of("test:designer", document.toString())));
		JsonObject first = BeeDesignerDocument.create("test:first");
		first.addProperty("definition_path", "test:first");
		String recipe = BeeDesignerDocument.addRecipe(first, "productivebeesgenesis:resource_production");
		JsonObject second = BeeDesignerDocument.create("test:second");
		second.addProperty("definition_path", "test:second");
		second.getAsJsonObject("recipes").add(recipe, first.getAsJsonObject("recipes").get(recipe).deepCopy());
		assertThrows(IllegalArgumentException.class, () -> BeeDesignerCompiler.files(Map.of("test:first", first.toString(), "test:second", second.toString())));
	}

	@Test
	void mixedProductionCompilesRealItemsFluidAndMultipleResourcesWithoutTouchingInventory() {
		JsonObject document = BeeDesignerDocument.create("test:mixed");
		ItemStack original = new ItemStack(Items.HONEY_BOTTLE, 9);
		original.set(DataComponents.CUSTOM_NAME, Component.literal("chosen contents"));
		JsonArray items = new JsonArray();
		items.add(BeeDesignerSelections.itemOutput(BeeDesignerSelections.item(original, REGISTRIES), REGISTRIES, 2, 5, 0.75));
		items.add(BeeDesignerSelections.itemOutput(BeeDesignerSelections.item(new ItemStack(Items.COPPER_INGOT), REGISTRIES), REGISTRIES, 1, 1, 1));
		JsonObject fluid = BeeDesignerSelections.fluidOutput(BeeDesignerSelections.fluid(new FluidStack(Fluids.WATER, 1000), REGISTRIES),
				REGISTRIES, 250).getAsJsonObject();
		JsonArray resources = JsonParser.parseString("[{\"kind\":\"energy\",\"energy_type\":\"FE\",\"amount\":\"1200\"},"
				+ "{\"kind\":\"chemical\",\"id\":\"mekanism:hydrogen\",\"amount\":\"400\"}]").getAsJsonArray();
		BeeDesignerProduction.replace(document, "main", true, items, fluid, resources, 60);
		var recipes = document.getAsJsonObject("recipes");
		assertEquals(3, recipes.size());
		var ops = REGISTRIES.createSerializationContext(JsonOps.INSTANCE);
		var hive = (AdvancedBeehiveRecipe) Recipe.CODEC.parse(ops, recipes.get("test:bee_designer/mixed/production/main/comb")).getOrThrow();
		assertEquals(ResourceLocation.parse("test:mixed"), hive.getRecipeOutputs().keySet().iterator().next().get(PbDataComponents.beeType()));
		var ordinary = (CentrifugeRecipe) Recipe.CODEC.parse(ops, recipes.get("test:bee_designer/mixed/production/main/items")).getOrThrow();
		assertEquals(250, ordinary.getFluidOutputs().getAmount());
		assertEquals(Fluids.WATER, ordinary.getFluidOutputs().getFluid());
		assertTrue(ordinary.getRecipeOutputs().keySet().stream().anyMatch(stack -> ItemStack.isSameItemSameComponents(stack, original)));
		assertEquals(2, ordinary.getRecipeOutputs().size());
		var expanded = (ResourceCentrifugeRecipe) Recipe.CODEC.parse(ops, recipes.get("test:bee_designer/mixed/production/main/resources")).getOrThrow();
		assertEquals(2, expanded.outputs().size());
		assertTrue(expanded.includePbOutputs());
		assertEquals(1200, expanded.outputs().getFirst().amount());
		assertEquals(400, expanded.outputs().get(1).amount());
		for (var recipe : recipes.asMap().values()) {
			assertDoesNotThrow(() -> BeeDesignerCompiler.validateAmounts(recipe.getAsJsonObject(), REGISTRIES));
		}
		assertEquals(9, original.getCount());
		assertEquals("chosen contents", original.getHoverName().getString());
	}

	@Test
	void productionEditsKeepStableIdsAndRetireRemovedRoutes() {
		JsonObject document = BeeDesignerDocument.create("test:stable");
		JsonArray items = new JsonArray();
		items.add(BeeDesignerDocument.itemOutput(JsonParser.parseString("{\"item\":\"minecraft:copper_ingot\"}").getAsJsonObject()));
		JsonArray resources = JsonParser.parseString("[{\"kind\":\"energy\",\"energy_type\":\"FE\",\"amount\":\"10\"}]").getAsJsonArray();
		BeeDesignerProduction.replace(document, "main", true, items, null, resources, 20);
		var initial = Set.copyOf(document.getAsJsonObject("recipes").keySet());
		BeeDesignerProduction.replace(document, "main", true, items, null, resources, 40);
		assertEquals(initial, document.getAsJsonObject("recipes").keySet());
		BeeDesignerProduction.replace(document, "main", false, new JsonArray(), null, resources, 40);
		assertEquals(1, document.getAsJsonObject("recipes").size());
		assertEquals(2, document.getAsJsonArray("disabled_recipes").size());
		BeeDesignerProduction.remove(document, "main");
		assertTrue(document.getAsJsonObject("recipes").isEmpty());
		assertEquals(3, document.getAsJsonArray("disabled_recipes").size());
		assertTrue(document.getAsJsonObject("production_nodes").isEmpty());
		assertThrows(IllegalArgumentException.class, () -> BeeDesignerProduction.replace(document, "invalid", false, items,
				new JsonObject(), resources, 20));
	}

	@Test
	void selectionsRejectLossyComponentsAndDoNotMutateFlowerUntilConversionSucceeds() {
		ItemStack chosen = new ItemStack(Items.HONEY_BOTTLE, 7);
		chosen.set(DataComponents.CUSTOM_NAME, Component.literal("specific contents"));
		JsonObject selection = BeeDesignerSelections.item(chosen, REGISTRIES);
		assertThrows(IllegalArgumentException.class, () -> BeeDesignerSelections.ingredient(selection, REGISTRIES, false));
		Ingredient exact = Ingredient.CODEC.parse(REGISTRIES.createSerializationContext(JsonOps.INSTANCE),
				BeeDesignerSelections.ingredient(selection, REGISTRIES, true)).getOrThrow();
		assertTrue(exact.test(chosen));
		assertFalse(exact.test(new ItemStack(Items.HONEY_BOTTLE)));
		JsonObject definition = BeeDesignerDocument.create("test:selection").getAsJsonObject("definition");
		JsonObject before = definition.deepCopy();
		assertThrows(IllegalArgumentException.class, () -> BeeDesignerSelections.flower(definition, selection, false, REGISTRIES));
		assertEquals(before, definition);
		FluidStack fluid = new FluidStack(Fluids.WATER, 1000);
		fluid.set(DataComponents.CUSTOM_NAME, Component.literal("specific fluid"));
		assertThrows(IllegalArgumentException.class, () -> BeeDesignerSelections.fluidOutput(BeeDesignerSelections.fluid(fluid, REGISTRIES), REGISTRIES, 100));
		assertEquals(7, chosen.getCount());
		assertEquals(1000, fluid.getAmount());
	}

	@Test
	void malformedSchemaNamesOutputRangesAndDeepPayloadsAreRejected() {
		JsonObject document = BeeDesignerDocument.create("test:shape");
		document.addProperty("definition_path", "test:shape");
		document.addProperty("schema_version", "1");
		assertThrows(IllegalArgumentException.class, () -> BeeDesignerCompiler.validateStructure(document));
		document.addProperty("schema_version", 1);
		JsonObject duplicate = BeeDesignerDocument.create("other:shape");
		duplicate.addProperty("definition_path", "other:shape");
		assertThrows(IllegalArgumentException.class, () -> BeeDesignerCompiler.files(Map.of("test:shape", document.toString(), "other:shape", duplicate.toString())));
		JsonObject recipe = JsonParser.parseString("{\"type\":\"productivebees:advanced_beehive\",\"results\":[{\"item\":{\"item\":\"minecraft:copper_ingot\"},\"min\":5,\"max\":2,\"chance\":1}]}").getAsJsonObject();
		assertThrows(IllegalArgumentException.class, () -> BeeDesignerCompiler.validateAmounts(recipe, REGISTRIES));
		recipe.getAsJsonArray("results").get(0).getAsJsonObject().addProperty("max", 5);
		recipe.getAsJsonArray("results").get(0).getAsJsonObject().addProperty("chance", 1.5);
		assertThrows(IllegalArgumentException.class, () -> BeeDesignerCompiler.validateAmounts(recipe, REGISTRIES));
		assertThrows(IllegalArgumentException.class, () -> BeeDesignerProtocol.parse("{\"nested\":" + "[".repeat(33) + "0" + "]".repeat(33) + "}"));
		assertDoesNotThrow(() -> BeeDesignerProtocol.parse("{\"text\":\"[[[\\\"quoted\\\"\"}"));
		recipe.getAsJsonArray("results").get(0).getAsJsonObject().addProperty("chance", 1);
		recipe.getAsJsonArray("results").get(0).getAsJsonObject().addProperty("min", "2");
		assertThrows(IllegalArgumentException.class, () -> BeeDesignerCompiler.validateAmounts(recipe, REGISTRIES));
		JsonObject breeding = JsonParser.parseString("{\"type\":\"productivebees:bee_breeding\",\"parentDeathChance\":1.1}").getAsJsonObject();
		assertThrows(IllegalArgumentException.class, () -> BeeDesignerCompiler.validateAmounts(breeding, REGISTRIES));
	}

	@Test
	void revisionLifecycleKeepsOldPackUntilActivationAndQuarantinesFailure(@TempDir Path world) throws IOException {
		Map<String, String> files = Map.of("pack.mcmeta", "{}", "data/test/recipe/example.json", "{}");
		var first = BeeDesignerStore.write(world, files, false);
		assertFalse(Files.exists(first.installed()));
		BeeDesignerStore.install(first);
		assertEquals("pending", BeeDesignerStore.inspect(world).get("phase").getAsString());
		BeeDesignerStore.complete(first, List.of());
		var rejected = BeeDesignerStore.write(world, files, false);
		BeeDesignerStore.install(rejected);
		BeeDesignerStore.reject(rejected, false, "revoked before reload");
		assertTrue(Files.exists(first.installed()));
		assertFalse(Files.exists(rejected.installed()));
		assertTrue(Files.exists(world.resolve("productivebeesgenesis/bee_designer/quarantine").resolve(rejected.source().getFileName())));
		assertEquals("rejected", BeeDesignerStore.inspect(world).get("phase").getAsString());
		var second = BeeDesignerStore.write(world, files, false);
		BeeDesignerStore.install(second);
		BeeDesignerStore.complete(second, List.of(first.packId(), "file/other.zip"));
		assertFalse(Files.exists(first.installed()));
		assertTrue(Files.exists(first.source()));
		assertTrue(Files.exists(second.installed()));
		assertEquals("committed", BeeDesignerStore.inspect(world).get("phase").getAsString());
	}

	@Test
	void storeRejectsCorruptRevisionsUnsafePathsAndPreservesUnknownJournal(@TempDir Path world) throws IOException {
		var files = Map.of("pack.mcmeta", "{}");
		var corrupt = BeeDesignerStore.write(world, files, false);
		Files.writeString(corrupt.source(), "corrupt", StandardCharsets.UTF_8);
		assertThrows(IOException.class, () -> BeeDesignerStore.install(corrupt));
		assertFalse(Files.exists(corrupt.installed()));
		assertThrows(IllegalArgumentException.class, () -> BeeDesignerStore.write(world,
				Map.of("pack.mcmeta", "{}", "data/test/../escape.json", "{}"), false));
		var pending = BeeDesignerStore.write(world, files, false);
		BeeDesignerStore.install(pending);
		assertEquals("pending", BeeDesignerStore.inspect(world).get("phase").getAsString());
		BeeDesignerStore.reject(pending, true, "reload result unknown");
		assertEquals("uncertain", BeeDesignerStore.inspect(world).get("phase").getAsString());
		assertTrue(Files.exists(pending.source()));
		var exported = BeeDesignerStore.write(world, files, true);
		assertThrows(IOException.class, () -> BeeDesignerStore.install(exported));
		try (ZipFile zip = new ZipFile(exported.source().resolveSibling(exported.source().getFileName().toString().replace(".zip", "-names.zip")).toFile())) {
			assertNotNull(zip.getEntry("pack.mcmeta"));
			assertNull(zip.getEntry("data/test/recipe/example.json"));
		}
		assertEquals("uncertain", BeeDesignerStore.inspect(world).get("phase").getAsString());
	}

	@Test
	void copyingBeeRemapsOwnedIdentityAndStableNodesButPreservesUnknownFields() {
		JsonObject original = BeeDesignerDocument.create("test:original");
		original.getAsJsonObject("definition").addProperty("third_party", "test:original");
		JsonArray items = new JsonArray();
		items.add(BeeDesignerDocument.itemOutput(BeeDesignerDocument.comb("test:original")));
		BeeDesignerProduction.replace(original, "main", true, items, null, new JsonArray(), 80);
		String breeding = BeeDesignerDocument.addRecipe(original, "productivebees:bee_breeding");
		original.getAsJsonObject("recipes").getAsJsonObject(breeding).addProperty("comment", "test:original");
		BeeDesignerDocument.addRecipe(original, "minecraft:crafting_shaped");
		String before = original.toString();
		JsonObject copy = BeeDesignerDocument.copyAs(original, "other:copied");
		assertEquals(before, original.toString());
		assertEquals("new", copy.get("baseline").getAsString());
		assertEquals("test:original", copy.getAsJsonObject("definition").get("third_party").getAsString());
		assertTrue(copy.getAsJsonObject("recipes").keySet().stream().allMatch(id -> id.startsWith("other:bee_designer/copied/")));
		for (var value : copy.getAsJsonObject("recipes").asMap().values()) {
			JsonObject recipe = value.getAsJsonObject();
			assertTrue(BeeDesignerReader.belongs(recipe, "other:copied"));
			if (recipe.has("comment")) {
				assertEquals("test:original", recipe.get("comment").getAsString());
			}
		}
		BeeDesignerProduction.replace(copy, "main", false, items, null, new JsonArray(), 80);
		assertEquals(1, copy.getAsJsonObject("production_nodes").getAsJsonObject("main").getAsJsonArray("recipe_ids").size());
		assertThrows(IllegalArgumentException.class, () -> BeeDesignerDocument.copyAs(original, "test:original"));
	}

	@Test
	void revisionReadbackAllowsIndexEnvelopeAtDocumentDepthLimit(@TempDir Path directory) throws IOException {
		JsonObject document = BeeDesignerDocument.create("test:depth_limit");
		JsonArray extension = new JsonArray();
		JsonArray leaf = extension;
		for (int layer = 1; layer < BeeDesignerProtocol.MAX_DEPTH - 1; layer++) {
			JsonArray nested = new JsonArray();
			leaf.add(nested);
			leaf = nested;
		}
		leaf.add("preserved");
		document.add("custom_extension", extension);
		assertDoesNotThrow(() -> BeeDesignerCompiler.validateStructure(document));
		Map<String, String> files = BeeDesignerCompiler.files(Map.of("test:depth_limit", document.toString()));
		String index = files.get("data/productivebeesgenesis/bee_designer/index.json");
		assertThrows(IllegalArgumentException.class, () -> BeeDesignerProtocol.checkDepth(index));
		var revision = BeeDesignerStore.write(directory, files, false);
		Map<String, String> restored = BeeDesignerStore.readRevision(directory, revision.source().getFileName().toString());
		assertEquals(document, JsonParser.parseString(restored.get("test:depth_limit")));
		JsonObject tooDeep = document.deepCopy();
		JsonArray extra = new JsonArray();
		extra.add(tooDeep.get("custom_extension"));
		tooDeep.add("custom_extension", extra);
		assertThrows(IllegalArgumentException.class, () -> BeeDesignerCompiler.validateStructure(tooDeep));
		assertThrows(IllegalArgumentException.class, () -> BeeDesignerCompiler.files(Map.of("test:depth_limit", tooDeep.toString())));
		Path single = directory.resolve("too-deep.json");
		Files.writeString(single, tooDeep.toString(), StandardCharsets.UTF_8);
		assertThrows(IllegalArgumentException.class, () -> BeeDesignerArchive.read(single));
	}

	@Test
	void exportedProjectsRoundTripAndZipImportRejectsTraversalAndExpandedOverflow(@TempDir Path directory) throws IOException {
		JsonObject original = BeeDesignerDocument.create("test:archive");
		original.getAsJsonObject("definition").addProperty("unknown_property", 42);
		BeeDesignerDocument.addRecipe(original, "productivebeesgenesis:resource_production");
		Path exported = BeeDesignerArchive.export(directory, original);
		assertEquals(original, JsonParser.parseString(BeeDesignerArchive.read(exported).get("test:archive")));
		Path unsafe = directory.resolve("unsafe.zip");
		try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(unsafe))) {
			zip.putNextEntry(new ZipEntry("../outside.json"));
			zip.write("{}".getBytes(StandardCharsets.UTF_8));
			zip.closeEntry();
		}
		assertThrows(IOException.class, () -> BeeDesignerArchive.read(unsafe));
		assertFalse(Files.exists(directory.getParent().resolve("outside.json")));
		Path oversized = directory.resolve("oversized.zip");
		try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(oversized))) {
			zip.putNextEntry(new ZipEntry("data/test/oversized.json"));
			zip.write(new byte[BeeDesignerStore.MAX_PACK_BYTES + 1]);
			zip.closeEntry();
		}
		assertThrows(IOException.class, () -> BeeDesignerArchive.read(oversized));
	}

	@Test
	void modelDefinitionAndPendingDraftStateSurviveSaveAndExport(@TempDir Path directory) throws IOException {
		JsonObject document = BeeDesignerDocument.create("test:model_draft");
		document.getAsJsonObject("definition").addProperty("model", "productivebees:geo/entity/beebee.geo.json");
		document.getAsJsonObject("definition").addProperty("renderer", "default");
		BeeDesignerDrafts.save(directory, document);
		var entry = BeeDesignerDrafts.list(directory).getFirst();
		assertTrue(entry.pending());
		assertTrue(entry.modified() > 0);
		assertEquals(document, BeeDesignerDrafts.read(directory, entry.id()));
		var files = BeeDesignerCompiler.files(Map.of(entry.id(), document.toString()));
		assertTrue(files.values().stream().anyMatch(value -> value.contains("productivebees:geo/entity/beebee.geo.json")));
		document.addProperty("baseline", BeeDesignerDocument.fingerprint(document));
		BeeDesignerDrafts.save(directory, document);
		assertFalse(BeeDesignerDrafts.list(directory).getFirst().pending());
		document.getAsJsonObject("definition").addProperty("attack", 30);
		BeeDesignerDrafts.save(directory, document);
		assertTrue(BeeDesignerDrafts.list(directory).getFirst().pending());
		JsonArray recovery = new JsonArray();
		JsonObject pending = new JsonObject();
		pending.addProperty("kind", "json");
		pending.addProperty("text", "{unfinished");
		recovery.add(pending);
		document.add("_editor_recovery", recovery);
		assertTrue(BeeDesignerArchive.kubeJsFiles(document).values().stream().noneMatch(value -> value.contains("{unfinished")));
	}

	@Test
	void recoveryAuditsChecksumsAndRetainsHistoryWhileRestoringConfirmedRevision(@TempDir Path world) throws IOException {
		JsonObject document = BeeDesignerDocument.create("test:recovery");
		var files = BeeDesignerCompiler.files(Map.of("test:recovery", document.toString()));
		var first = BeeDesignerStore.write(world, files, false);
		BeeDesignerStore.install(first);
		BeeDesignerStore.complete(first, List.of());
		var pending = BeeDesignerStore.write(world, files, false);
		BeeDesignerStore.install(pending);
		try (ZipFile active = new ZipFile(pending.installed().toFile())) {
			BeeDesignerStore.reject(pending, true, "verification interrupted after loading");
			var audit = BeeDesignerStore.audit(world, List.of(pending.packId()));
			assertEquals(document, JsonParser.parseString(audit.documents().get("test:recovery")));
			assertTrue(Files.exists(pending.installed()));
			assertNotNull(active.getEntry("pack.mcmeta"));
			BeeDesignerStore.reconcile(world, audit);
		}
		assertTrue(Files.exists(pending.installed()));
		assertFalse(Files.exists(first.installed()));
		assertTrue(Files.exists(first.source()));
		assertEquals("committed", BeeDesignerStore.inspect(world).get("phase").getAsString());
		assertEquals(document.toString(), BeeDesignerStore.readRevision(world, first.source().getFileName().toString()).get("test:recovery"));
		assertThrows(IOException.class, () -> BeeDesignerStore.readRevision(world, "../outside.zip"));
		var unchanged = BeeDesignerStore.audit(world, List.of(pending.packId()));
		Files.writeString(pending.installed(), "different bytes", StandardCharsets.UTF_8);
		assertThrows(IOException.class, () -> BeeDesignerStore.reconcile(world, unchanged));
		assertEquals("committed", BeeDesignerStore.inspect(world).get("phase").getAsString());
	}

	@Test
	void localDraftsKeepEachBeeAndFullComponentsWithoutReplacingCorruptData(@TempDir Path directory) throws IOException {
		JsonObject first = BeeDesignerDocument.create("test:first_draft");
		first.getAsJsonObject("definition").addProperty("third_party_field", "完整保留");
		String recipeId = BeeDesignerDocument.addRecipe(first, "minecraft:crafting_shapeless");
		JsonObject recipe = first.getAsJsonObject("recipes").getAsJsonObject(recipeId);
		JsonObject result = recipe.getAsJsonObject("result");
		result.addProperty("count", 3);
		result.getAsJsonObject("components").addProperty("minecraft:custom_name", "\"Draft egg\"");
		BeeDesignerDrafts.save(directory, first);
		JsonObject second = BeeDesignerDocument.create("other:second_draft");
		BeeDesignerDrafts.save(directory, second);
		assertEquals(2, BeeDesignerDrafts.list(directory).size());
		assertEquals(first, BeeDesignerDrafts.read(directory, "test:first_draft"));
		assertEquals(second, BeeDesignerDrafts.read(directory, "other:second_draft"));
		Path firstFile = directory.resolve("drafts/test/first_draft.json");
		Files.writeString(firstFile, "损坏但必须保留的原文", StandardCharsets.UTF_8);
		IllegalStateException failure = assertThrows(IllegalStateException.class, () -> BeeDesignerDrafts.save(directory, first));
		assertTrue(failure.getMessage().startsWith("Not a JSON Object:"));
		assertEquals("损坏但必须保留的原文", Files.readString(firstFile, StandardCharsets.UTF_8));
		assertFalse(BeeDesignerDrafts.list(directory).stream().filter(entry -> entry.id().equals("test:first_draft")).findFirst().orElseThrow().problem().isBlank());
		Path archived = BeeDesignerDrafts.archive(directory, "test:first_draft");
		assertEquals("损坏但必须保留的原文", Files.readString(archived, StandardCharsets.UTF_8));
		assertFalse(Files.exists(firstFile));
		assertEquals(1, BeeDesignerDrafts.list(directory).size());
		assertThrows(IOException.class, () -> BeeDesignerDrafts.read(directory, "test:../outside"));
		assertEquals(second, BeeDesignerDrafts.read(directory, "other:second_draft"));
	}

	@Test
	void eggIdentityRoundTripsConfigurableAndNativeBeesAndRejectsMisleadingComponents() {
		JsonObject configured = BeeDesignerEggs.output("test:mixed");
		configured.addProperty("count", 4);
		configured.getAsJsonObject("components").addProperty("minecraft:custom_name", "\"Recipe egg\"");
		ItemStack stack = BeeDesignerEggs.validate(configured, REGISTRIES);
		assertEquals(ResourceLocation.parse("test:mixed"), BeeDesignerEggs.bee(stack));
		assertEquals(4, stack.getCount());
		assertEquals("Recipe egg", stack.getHoverName().getString());
		var nativeIds = BeeDesignerEggs.bees().stream().filter(id -> !id.equals("minecraft:bee"))
				.filter(id -> BuiltInRegistries.ENTITY_TYPE.containsKey(ResourceLocation.parse(id))).toList();
		assertFalse(nativeIds.isEmpty());
		for (String nativeId : nativeIds) {
			JsonObject nativeEgg = BeeDesignerEggs.output(nativeId);
			assertEquals(ResourceLocation.parse(nativeId), BeeDesignerEggs.bee(nativeEgg));
			assertEquals(ResourceLocation.parse(nativeId), BeeDesignerEggs.bee(BeeDesignerEggs.validate(nativeEgg, REGISTRIES)));
		}
		String nativeId = nativeIds.getFirst();
		JsonObject retargeted = BeeDesignerEggs.retarget(configured, nativeId);
		assertEquals(4, retargeted.get("count").getAsInt());
		assertEquals("Recipe egg", BeeDesignerEggs.validate(retargeted, REGISTRIES).getHoverName().getString());
		JsonObject invalid = configured.deepCopy();
		JsonObject entity = invalid.getAsJsonObject("components").getAsJsonObject("minecraft:entity_data");
		entity.add("types", entity.remove("type"));
		assertNull(BeeDesignerEggs.bee(invalid));
		assertThrows(IllegalArgumentException.class, () -> BeeDesignerEggs.validate(invalid, REGISTRIES));
		JsonObject wrongEntity = retargeted.deepCopy();
		wrongEntity.getAsJsonObject("components").getAsJsonObject("minecraft:entity_data").addProperty("id", "minecraft:pig");
		assertNull(BeeDesignerEggs.bee(wrongEntity));
		JsonObject fractional = configured.deepCopy();
		fractional.addProperty("count", 1.5);
		assertThrows(IllegalArgumentException.class, () -> BeeDesignerEggs.validate(fractional, REGISTRIES));
		JsonObject legacy = configured.deepCopy();
		legacy.getAsJsonObject("components").addProperty("minecraft:entity_data", "{id:\"productivebees:configurable_bee\",type:\"test:mixed\",Age:-24000}");
		assertEquals(ResourceLocation.parse("test:mixed"), BeeDesignerEggs.bee(BeeDesignerEggs.validate(legacy, REGISTRIES)));
		assertTrue(BeeDesignerEggs.normalize(legacy).getAsJsonObject("components").getAsJsonObject("minecraft:entity_data").has("Age"));
	}
}
