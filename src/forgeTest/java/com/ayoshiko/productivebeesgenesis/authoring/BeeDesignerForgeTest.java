package com.ayoshiko.productivebeesgenesis.authoring;

import com.ayoshiko.productivebeesgenesis.port.ForgeItemStackCodec;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import cy.jdkdigital.productivebees.common.recipe.BeeBreedingRecipe;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.FilePackResources;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.PathPackResources;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.server.packs.resources.Resource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class BeeDesignerForgeTest {
	private static final String BEE = "review:amber";
	private static final String DEFINITION = "data/review/productivebees/nested/amber.json";
	private static final String RECIPE = "data/review/recipes/nested/conversion.json";
	private static final String LANGUAGE = "assets/productivebees/lang/en_us.json";
	private static final String TRANSLATION = "{\"entity.productivebees.amber_bee\":\"Amber\"}";
	private static final String CONVERSION = """
			{"type":"productivebees:block_conversion","bee":"review:amber","chance":70,
			 "from":{"Name":"minecraft:chipped_anvil"},"to":{"Name":"minecraft:anvil"}}
			""";

	@TempDir Path root;

	@Test
	void forgeDatapackUsesPluralRecipeDirectoryAndConvertsSingleOwner() throws IOException {
		Path data = root.resolve("datapacks/example");
		write(data.resolve(DEFINITION), "{}");
		write(data.resolve(RECIPE), CONVERSION);
		write(data.resolve("data/review/recipe/ignored.json"), CONVERSION);
		write(data.resolve(LANGUAGE), TRANSLATION);
		var catalog = BeeDesignerInstanceCatalog.read(root);
		assertTrue(catalog.problems().isEmpty(), catalog.problems().toString());
		JsonObject project = json(catalog.documents().get(BEE));
		assertEquals("review:nested/amber", project.get("definition_path").getAsString());
		assertEquals("Amber", project.getAsJsonObject("names").get("en_us").getAsString());
		JsonObject recipes = project.getAsJsonObject("recipes");
		assertEquals(Set.of("review:nested/conversion"), recipes.keySet());
		JsonObject recipe = recipes.getAsJsonObject("review:nested/conversion");
		assertEquals(Set.of(BEE), BeeDesignerWorldConversions.owners(recipe));
		assertFalse(recipe.has("bee"));
		assertEquals(0.71, recipe.get("chance").getAsDouble());
		assertEquals(70, json(BeeDesignerCompiler.nativeRecipe(recipe)).get("chance").getAsInt());
	}

	@Test
	void modJarConvertsNumericGenesAndSharedSpawningResultsBeforeEditing() throws IOException {
		zip(root.resolve("mods/sample.jar"), Map.of(
				"META-INF/mods.toml", "[[mods]]\nmodId=\"productivebees\"\n",
				DEFINITION, "{\"attributes\":{\"behavior\":1,\"endurance\":2,\"unknown\":77}}",
				"data/review/recipes/bee_spawning/gravel.json", """
						{"type":"productivebees:bee_spawning","ingredient":{"item":"productivebees:gravel_nest"},
						 "results":[{"bee":"review:amber"},{"bee":"review:opal"}]}
						"""));
		var catalog = BeeDesignerInstanceCatalog.read(root);
		assertTrue(catalog.problems().isEmpty(), catalog.problems().toString());
		JsonObject project = json(catalog.documents().get(BEE));
		assertEquals("pb", project.getAsJsonObject("_editor_origin").get("kind").getAsString());
		JsonObject genes = project.getAsJsonObject("definition").getAsJsonObject("attributes");
		assertEquals("behavior.nocturnal", genes.get("behavior").getAsString());
		assertEquals("endurance.medium", genes.get("endurance").getAsString());
		assertEquals(77, genes.get("unknown").getAsInt());
		JsonObject spawn = project.getAsJsonObject("recipes").getAsJsonObject("review:bee_spawning/gravel");
		assertEquals(Set.of(BEE, "review:opal"), BeeDesignerLifecycle.recipeOwners(spawn));
		JsonObject active = BeeDesignerLifecycle.activeRecipe(project, spawn, Set.of(BEE));
		assertEquals(Set.of("review:opal"), BeeDesignerLifecycle.recipeOwners(active));
		JsonObject nativeRecipe = json(BeeDesignerCompiler.nativeRecipe(active));
		assertEquals(JsonParser.parseString("[{\"bee\":\"review:opal\"}]"), nativeRecipe.get("results"));
	}

	@Test
	void breedingTemplateRoundTripsThroughPb12SerializerAndRetargetsSelfConditions() {
		JsonObject document = BeeDesignerDocument.create(BEE);
		String id = BeeDesignerDocument.addRecipe(document, "productivebees:bee_breeding");
		JsonObject recipe = document.getAsJsonObject("recipes").getAsJsonObject(id);
		recipe.addProperty("parent1", "review:copper");
		recipe.addProperty("parent2", "review:zinc");
		recipe.addProperty("parentDeathChance", 0.125);
		recipe.add("conditions", JsonParser.parseString("""
				[{"type":"productivebees:bee_exists","bee":"review:amber"},
				 {"type":"productivebees:bee_exists","bee":"review:copper"}]
				"""));
		JsonObject original = recipe.deepCopy();
		var serializer = new BeeBreedingRecipe.Serializer<BeeBreedingRecipe>(BeeBreedingRecipe::new);
		var location = new ResourceLocation(id);
		assertThrows(com.google.gson.JsonSyntaxException.class, () -> serializer.fromJson(location, recipe));
		var nativeData = json(BeeDesignerCompiler.nativeRecipe(recipe));
		assertNotNull(serializer.fromJson(location, nativeData).offspring);
		assertEquals(JsonParser.parseString("[\"review:amber\"]"), nativeData.get("offspring"));
		assertEquals(original, BeeDesignerForgeData.portableRecipe(nativeData));
		String target = "review:opal";
		var planned = BeeDesignerRecipeTemplates.plan(document, id, Map.of(target, BeeDesignerDocument.create(target).toString()), false);
		var recipes = json(planned.drafts().documents().get(target)).getAsJsonObject("recipes");
		var copied = recipes.entrySet().iterator().next().getValue().getAsJsonObject();
		assertEquals(target, copied.getAsJsonPrimitive("offspring").getAsString());
		var exported = json(BeeDesignerCompiler.nativeRecipe(copied));
		assertNotNull(serializer.fromJson(location, exported).offspring);
		assertEquals(target, exported.getAsJsonArray("offspring").get(0).getAsString());
		assertEquals(target, exported.getAsJsonArray("conditions").get(0).getAsJsonObject().get("bee").getAsString());
		assertEquals("review:copper", exported.getAsJsonArray("conditions").get(1).getAsJsonObject().get("bee").getAsString());
		assertEquals(original.get("parent1"), exported.get("parent1"));
		assertEquals(original.get("parent2"), exported.get("parent2"));
		assertEquals(original.get("parentDeathChance"), exported.get("parentDeathChance"));
		String script = BeeDesignerCraftingExport.script(exported, id);
		assertTrue(script.contains("event.custom(JSON.parse("));
		assertEquals(exported, json(script.substring(script.indexOf('`') + 1, script.lastIndexOf('`'))));
		BeeDesignerCompiler.validateAmounts(copied, null);
		copied.addProperty("parentDeathChance", 1.01);
		assertThrows(IllegalArgumentException.class, () -> BeeDesignerCompiler.validateAmounts(copied, null));
		assertEquals(original, recipe);
	}

	@Test
	void instanceBreedingImportsOneChildAndRejectsLossyAlternatives() throws IOException {
		Path data = root.resolve("datapacks/example");
		write(data.resolve(DEFINITION), "{}");
		var input = json("""
				{"type":"productivebees:bee_breeding","parent1":"review:copper","parent2":"review:zinc",
				 "offspring":["review:amber"],"conditions":[{"type":"productivebees:bee_exists","bee":"review:amber"}]}
				""");
		write(data.resolve("data/review/recipes/breeding.json"), input.toString());
		var catalog = BeeDesignerInstanceCatalog.read(root);
		assertTrue(catalog.problems().isEmpty(), catalog.problems().toString());
		var recipe = json(catalog.documents().get(BEE)).getAsJsonObject("recipes").getAsJsonObject("review:breeding");
		assertEquals(BEE, recipe.getAsJsonPrimitive("offspring").getAsString());
		assertEquals(input, BeeDesignerForgeData.nativeRecipe(recipe));
		input.getAsJsonArray("offspring").add("review:other");
		assertThrows(IllegalArgumentException.class, () -> BeeDesignerForgeData.portableRecipe(input));
		input.add("offspring", JsonParser.parseString("[]"));
		assertThrows(IllegalArgumentException.class, () -> BeeDesignerForgeData.portableRecipe(input));
	}

	@Test
	void spawningTemplateUsesPb12ResultObjectsAndPreservesEditorArray() {
		JsonObject document = BeeDesignerDocument.create(BEE);
		String id = BeeDesignerDocument.addRecipe(document, "productivebees:bee_spawning");
		JsonObject recipe = document.getAsJsonObject("recipes").getAsJsonObject(id);
		JsonObject before = recipe.deepCopy();
		assertEquals(JsonParser.parseString("[{\"bee\":\"review:amber\"}]"),
				json(BeeDesignerCompiler.nativeRecipe(recipe)).get("results"));
		assertEquals(before, recipe);
	}

	@Test
	void conversionChancesUseTheCorrectPb12RollComparison() {
		for (String type : List.of("productivebees:bee_conversion", "productivebees:block_conversion", "productivebees:item_conversion")) {
			JsonObject recipe = BeeDesignerDocument.recipe(type);
			for (int successes : List.of(0, 1, 30, 99, 100)) {
				recipe.addProperty("chance", successes / 100.0);
				int threshold = json(BeeDesignerCompiler.nativeRecipe(recipe)).get("chance").getAsInt();
				int accepted = 0;
				for (int roll = 0; roll < 100; roll++) {
					if (type.equals("productivebees:bee_conversion") ? roll < threshold : roll <= threshold) accepted++;
				}
				assertEquals(successes, accepted, type);
			}
		}
		JsonObject fishing = BeeDesignerDocument.recipe("productivebees:bee_fishing");
		fishing.addProperty("chance", 0.05);
		assertEquals(0.05, json(BeeDesignerCompiler.nativeRecipe(fishing)).get("chance").getAsDouble());
	}

	@Test
	void bottlerExportsForgeInputOutputAndRootAmount() {
		JsonObject recipe = json("""
				{"type":"productivebees:bottler","ingredient":{"item":"minecraft:honey_bottle"},
				 "fluid":{"fluid":"minecraft:water","amount":750},"result":{"id":"minecraft:bee_spawn_egg"}}
				""");
		JsonObject result = json(BeeDesignerCompiler.nativeRecipe(recipe));
		assertEquals(recipe.get("ingredient"), result.get("input"));
		assertEquals(json("{\"item\":\"minecraft:bee_spawn_egg\"}"), result.get("output"));
		assertEquals(750, result.get("amount").getAsInt());
		assertFalse(result.getAsJsonObject("fluid").has("amount"));
		assertFalse(result.has("ingredient") || result.has("result"));
	}

	@Test
	void snapshotAndSourceMergeCannotBringBackNativeAliasesOrInternalMarkers() {
		var document = BeeDesignerDocument.create(BEE);
		var nativeRecipe = json(CONVERSION);
		nativeRecipe.addProperty("productivebeesgenesis:designer_recipe", true);
		nativeRecipe.addProperty("external_note", "keep");
		var portable = BeeDesignerForgeData.portableRecipe(nativeRecipe);
		document.getAsJsonObject("recipes").add("review:nested/conversion", portable);
		try (var pack = new PathPackResources("file/example", root, false)) {
			Resource resource = new Resource(pack, () -> new ByteArrayInputStream(nativeRecipe.toString().getBytes(StandardCharsets.UTF_8)));
			var snapshot = new BeeDesignerReader.Snapshot(document, Map.of("review:nested/conversion", resource), 5);
			var loaded = BeeDesignerReader.readSources(snapshot);
			assertEquals(document.get("recipes"), loaded.get("recipes"));
			assertEquals("keep", portable.get("external_note").getAsString());
			assertFalse(portable.has("productivebeesgenesis:designer_recipe"));
			assertFalse(portable.has("bee"));
			assertEquals(BeeDesignerDocument.fingerprint(loaded), loaded.get("baseline").getAsString());
		}
	}

	@Test
	void definitionPublicationChecksTheExactForgeDataWithoutMutatingTheProject() {
		var definition = json("""
				{"attributes":{"endurance":"endurance.strong","temper":"temper.passive"},
				 "conditions":[{"type":"neoforge:mod_loaded","modid":"productivebees"}],
				 "extension":{"tag":"c:unchanged"}}
				""");
		var original = definition.deepCopy();
		var nativeData = BeeDesignerForgeData.nativeDefinition(definition);
		assertEquals(3, nativeData.getAsJsonObject("attributes").get("endurance").getAsInt());
		assertEquals("forge:mod_loaded", nativeData.getAsJsonArray("conditions").get(0).getAsJsonObject().get("type").getAsString());
		assertEquals(original.get("extension"), nativeData.get("extension"));
		assertEquals(original, definition);
		assertTrue(BeeDesignerForgeData.matchesDefinition(definition, nativeData.toString()));
		assertTrue(BeeDesignerForgeData.matchesDefinition(definition, original.toString()));
		var snapshot = BeeDesignerDocument.create(BEE);
		snapshot.add("definition", BeeDesignerForgeData.portableDefinition(nativeData.toString()));
		var managed = snapshot.deepCopy();
		managed.add("definition", original);
		assertTrue(BeeDesignerReader.sameManagedState(snapshot, managed));
		nativeData.getAsJsonObject("attributes").addProperty("endurance", 1);
		assertFalse(BeeDesignerForgeData.matchesDefinition(definition, nativeData.toString()));
		snapshot.add("definition", BeeDesignerForgeData.portableDefinition(nativeData.toString()));
		assertFalse(BeeDesignerReader.sameManagedState(snapshot, managed));
	}

	@Test
	void batchConditionsApplyOnlyToValidationAndShareOneLimit() {
		var source = json("""
				{"conditions":[{"type":"productivebees:bee_exists","bee":"review:amber"}],
				 "neoforge:conditions":[{"type":"neoforge:or","values":[
				   {"type":"productivebees:bee_exists","bee":"review:opal"},
				   {"type":"productivebees:bee_exists","bee":"review:other"}]}]}
				""");
		var original = source.deepCopy();
		var draft = new ResourceLocation(BEE);
		var evaluated = BeeDesignerCompiler.activationConditions(source, draft, Set.of(new ResourceLocation("review:opal")));
		assertEquals(JsonParser.parseString("""
				[{"type":"forge:true"},{"type":"forge:or","values":[{"type":"forge:true"},
				 {"type":"productivebees:bee_exists","bee":"review:other"}]}]
				"""), evaluated);
		assertEquals(original, source);
		var exported = BeeDesignerForgeData.nativeRecipe(source);
		assertEquals(2, exported.getAsJsonArray("conditions").size());
		assertFalse(exported.has("neoforge:conditions"));
		assertEquals(BEE, exported.getAsJsonArray("conditions").get(0).getAsJsonObject().get("bee").getAsString());
		while (source.getAsJsonArray("conditions").size() < 32) {
			source.getAsJsonArray("conditions").add(json("{\"type\":\"forge:true\"}"));
		}
		assertThrows(IllegalArgumentException.class, () -> BeeDesignerCompiler.activationConditions(source, draft, Set.of()));
	}

	@Test
	void bottlerAndCraftingOutputsRetainTheEggEntityAndOtherNbt() {
		for (String type : List.of("productivebees:bottler", "minecraft:crafting_shapeless", "minecraft:crafting_shaped")) {
			var recipe = BeeDesignerDocument.recipe(type);
			var result = json("""
					{"item":"productivebees:spawn_egg_configurable_bee","nbt":{
					 "EntityTag":{"type":"review:amber","id":"productivebees:configurable_bee"},"note":"keep"}}
					""");
			boolean bottler = type.equals("productivebees:bottler");
			if (bottler) {
				recipe.add("input", json("{\"item\":\"minecraft:glass_bottle\"}"));
				recipe.add("fluid", json("{\"tag\":\"forge:honey\"}"));
				recipe.addProperty("amount", 575);
			}
			String key = bottler ? "output" : "result";
			recipe.add(key, result);
			var project = BeeDesignerForgeData.portableRecipe(recipe);
			var components = project.getAsJsonObject("result").getAsJsonObject("components");
			assertEquals(BEE, components.getAsJsonObject("minecraft:entity_data").get("type").getAsString());
			var exported = BeeDesignerForgeData.nativeRecipe(project);
			assertEquals(ForgeItemStackCodec.tag(result.get("nbt")), ForgeItemStackCodec.tag(exported.getAsJsonObject(key).get("nbt")));
			if (bottler) assertEquals(575, exported.get("amount").getAsInt());
		}
	}

	@Test
	void mbdSizedEggKeepsEntityIdentityAndAmountWithoutChangingInputMatching() {
		var raw = json("""
				{"type":"mbd2:press", "duration":20,
				 "inputs":{"item":[{"content":{"type":"mbd2:sized","count":1,"ingredient":{
				   "type":"forge:partial_nbt","item":"productivebees:configurable_honeycomb","nbt":"{EntityTag:{type:'review:amber'}}"}}}]},
				 "outputs":{"item":[{"content":{"type":"mbd2:sized","count":2,"ingredient":{
				   "type":"forge:nbt","item":"productivebees:spawn_egg_configurable_bee",
				   "nbt":"{EntityTag:{type:'review:amber',id:'productivebees:configurable_bee',age:42L},note:1b}"}}}]}}
				""");
		var before = raw.deepCopy();
		var project = BeeDesignerForgeData.portableRecipe(raw);
		var entries = BeeDesignerMachineRecipes.entries(project);
		var input = entries.get(0).value();
		assertFalse(input.get("strict").getAsBoolean());
		assertEquals(BEE, input.getAsJsonObject("components").get("productivebees:bee_type").getAsString());
		var identity = BeeDesignerEggs.normalize(BeeDesignerMachineRecipes.itemIdentity(entries.get(1)));
		assertEquals(BEE, identity.getAsJsonObject("components").getAsJsonObject("minecraft:entity_data").get("type").getAsString());
		var output = BeeDesignerForgeData.nativeRecipe(project).getAsJsonObject("outputs").getAsJsonArray("item")
				.get(0).getAsJsonObject().getAsJsonObject("content");
		assertEquals(2, output.get("count").getAsInt());
		var original = raw.getAsJsonObject("outputs").getAsJsonArray("item").get(0).getAsJsonObject().getAsJsonObject("content");
		assertEquals(ForgeItemStackCodec.tag(original.getAsJsonObject("ingredient").get("nbt")),
				ForgeItemStackCodec.tag(output.getAsJsonObject("ingredient").get("nbt")));
		assertEquals(before, raw);
	}

	@Test
	void mbdOutputCombKeepsThePortableBeeTypeMatcher() {
		var raw = json("""
				{"type":"mbd2:press","duration":20,"outputs":{"item":[{"content":{"type":"mbd2:sized","count":3,
				 "ingredient":{"type":"forge:nbt","item":"productivebees:configurable_honeycomb",
				 "nbt":"{EntityTag:{type:'review:amber'},foreign:9L}"}}}]}}
				""");
		var portable = BeeDesignerForgeData.portableRecipe(raw);
		var components = BeeDesignerMachineRecipes.entries(portable).get(0).value().getAsJsonObject("components");
		assertTrue(components.has("productivebees:bee_type"));
		assertFalse(components.has("minecraft:entity_data"));
		assertEquals(BEE, components.get("productivebees:bee_type").getAsString());
		var restored = BeeDesignerForgeData.nativeRecipe(portable).getAsJsonObject("outputs").getAsJsonArray("item")
				.get(0).getAsJsonObject().getAsJsonObject("content");
		assertEquals(3, restored.get("count").getAsInt());
		assertEquals(9L, ForgeItemStackCodec.tag(restored.getAsJsonObject("ingredient").get("nbt")).getLong("foreign"));
	}

	@Test
	void mbdChemicalFamiliesRoundTripSeparatelyWhileOrderAndQuantitiesWithinEachFamilyRemainStrict() {
		var recipe = json("""
				{"type":"mbd2:press","duration":20,"inputs":{"mek_chemical":[
				 {"content":{"gas":"mekanism:hydrogen","amount":4000000000}},
				 {"content":{"slurry":"mekanism:dirty_iron","amount":9}},
				 {"content":{"pigment":"mekanism:red","amount":17}},
				 {"content":{"infuse_type":"mekanism:carbon","amount":23}},
				 {"content":{"gas":"mekanism:oxygen","amount":2}}]}}
				""");
		var exported = BeeDesignerForgeData.nativeRecipe(recipe);
		var inputs = exported.getAsJsonObject("inputs");
		assertEquals(Set.of("mek_gas", "mek_slurry", "mek_infuse", "mek_pigment"), inputs.keySet());
		var gas = inputs.getAsJsonArray("mek_gas");
		assertEquals(4000000000L, gas.get(0).getAsJsonObject().getAsJsonObject("content").get("amount").getAsLong());
		var portable = BeeDesignerForgeData.portableRecipe(exported);
		BeeDesignerMachineRuntime.validateRoundTrip(recipe, portable, null);
		gas.add(gas.remove(0));
		assertThrows(IllegalArgumentException.class, () -> BeeDesignerMachineRuntime.validateRoundTrip(recipe,
				BeeDesignerForgeData.portableRecipe(exported), null));
		gas.add(gas.remove(0));
		gas.get(0).getAsJsonObject().getAsJsonObject("content").addProperty("amount", 1);
		assertThrows(IllegalArgumentException.class, () -> BeeDesignerMachineRuntime.validateRoundTrip(recipe,
				BeeDesignerForgeData.portableRecipe(exported), null));
	}

	@Test
	void installationIsReadOnlyUntilCommitAndRefusesChangedTargets() throws IOException {
		String path = "kubejs/" + LANGUAGE;
		write(root.resolve(path), "{\"unrelated\":\"keep\"}");
		var files = Map.of(path, TRANSLATION, "kubejs/" + DEFINITION, "{}");
		var plan = BeeDesignerInstallation.prepareKubeJs(root, files);
		assertEquals(1, plan.createCount());
		assertEquals(1, plan.replaceCount());
		assertFalse(Files.exists(plan.backupDirectory()));
		assertFalse(Files.exists(root.resolve("kubejs/" + DEFINITION)));
		write(root.resolve(path), "{\"unrelated\":\"external\"}");
		assertThrows(IOException.class, () -> BeeDesignerInstallation.install(plan));
		assertFalse(Files.exists(root.resolve("kubejs/" + DEFINITION)));
		var refreshed = BeeDesignerInstallation.prepareKubeJs(root, files);
		BeeDesignerInstallation.install(refreshed);
		assertEquals("external", json(Files.readString(root.resolve(path))).get("unrelated").getAsString());
		assertEquals("{\"unrelated\":\"external\"}", Files.readString(refreshed.backupDirectory().resolve("original").resolve(path)));
		assertEquals(2, BeeDesignerInstallation.prepareKubeJs(root, files).unchangedCount());
	}

	@Test
	void uncertainRevisionWaitsForSelectionAndPreservesTheLastCommittedArchive() throws IOException {
		JsonObject document = BeeDesignerDocument.create(BEE);
		String index = "data/productivebeesgenesis/bee_designer/index.json";
		var files = Map.of("pack.mcmeta", "{\"pack\":{\"pack_format\":15,\"description\":\"test\"}}",
				index, "{\"review:amber\":" + document + "}", DEFINITION, document.get("definition").toString());
		var first = BeeDesignerStore.write(root, files, false);
		BeeDesignerStore.install(first);
		BeeDesignerStore.complete(first, List.of());
		assertEquals(document, json(BeeDesignerArchive.read(first.source()).get(BEE)));
		var identity = BeeDesignerOperation.create(UUID.randomUUID(), UUID.randomUUID(), "f".repeat(64), "import",
				Map.of(BEE, "new"), Map.of(BEE, document.toString()));
		var second = BeeDesignerStore.write(root, files, false, identity);
		BeeDesignerStore.install(second);
		BeeDesignerStore.reject(second, true, "reload failed");
		assertEquals("uncertain", BeeDesignerStore.inspect(root).get("phase").getAsString());
		assertTrue(Files.exists(second.installed()));
		assertThrows(IOException.class, () -> BeeDesignerStore.audit(root, List.of(first.packId(), second.packId())));
		var audit = BeeDesignerStore.audit(root, List.of(first.packId()));
		assertEquals(first.packId(), audit.active().packId());
		assertEquals(document, json(audit.documents().get(BEE)));
		BeeDesignerStore.reconcile(root, audit);
		assertFalse(Files.exists(second.installed()));
		assertTrue(Files.exists(second.source()));
		assertTrue(Files.exists(first.installed()));
		assertEquals("rejected", BeeDesignerStore.operation(root, identity.token(), identity.owner(), identity.requestDigest()).get("phase").getAsString());
	}

	@Test
	void malformedNeighborDoesNotHideOtherForgeRecipes() throws IOException {
		Path data = root.resolve("datapacks/example");
		write(data.resolve(DEFINITION), "{}");
		write(data.resolve(RECIPE), CONVERSION);
		String broken = "data/review/recipes/broken.json";
		write(data.resolve(broken), "{\"type\":");
		var catalog = BeeDesignerInstanceCatalog.read(root);
		assertEquals(1, catalog.problems().size());
		assertTrue(catalog.problems().get(0).contains(broken));
		assertTrue(json(catalog.documents().get(BEE)).getAsJsonObject("recipes").has("review:nested/conversion"));
	}

	@Test
	void biomeFieldsUseSpawningTagOrFishingIdsAndNeverSilentlyDropASelection() {
		var spawn = json("""
				{"type":"productivebees:bee_spawning","biomes":["#c:is_sandy"],"results":["review:amber"]}
				""");
		assertEquals("#forge:is_sandy", BeeDesignerForgeData.nativeRecipe(spawn).getAsJsonPrimitive("biomes").getAsString());
		spawn.getAsJsonArray("biomes").add("#minecraft:is_end");
		assertThrows(IllegalArgumentException.class, () -> BeeDesignerForgeData.nativeRecipe(spawn));
		var fishing = BeeDesignerDocument.recipe("productivebees:bee_fishing");
		fishing.addProperty("biomes", "minecraft:river");
		assertEquals(JsonParser.parseString("[\"minecraft:river\"]"), BeeDesignerForgeData.nativeRecipe(fishing).get("biomes"));
		fishing.addProperty("biomes", "#minecraft:is_river");
		assertThrows(IllegalArgumentException.class, () -> BeeDesignerForgeData.nativeRecipe(fishing));
	}

	@Test
	void rollbackRestoresReplacementsRescuesCreatesAndReportsLaterEdits() throws ReflectiveOperationException, IOException {
		String replaced = "kubejs/" + DEFINITION;
		String created = "kubejs/" + RECIPE;
		String edited = "kubejs/" + LANGUAGE;
		write(root.resolve(replaced), "{\"previous\":true}");
		var plan = BeeDesignerInstallation.prepareKubeJs(root, Map.of(replaced, "{}", created, CONVERSION, edited, TRANSLATION));
		BeeDesignerInstallation.install(plan);
		write(root.resolve(edited), "{\"later\":\"keep\"}");
		var failure = new IOException("post-install verification failed");
		var rollback = BeeDesignerInstallation.class.getDeclaredMethod("rollback", BeeDesignerInstallation.Plan.class, List.class, Throwable.class);
		rollback.setAccessible(true);
		assertEquals(List.of(edited), rollback.invoke(null, plan, plan.changes(), failure));
		assertEquals(1, failure.getSuppressed().length);
		assertEquals("{\"previous\":true}", Files.readString(root.resolve(replaced)));
		assertFalse(Files.exists(root.resolve(created)));
		assertEquals(CONVERSION, Files.readString(plan.backupDirectory().resolve("failed").resolve(created)));
		assertEquals("{\"later\":\"keep\"}", Files.readString(root.resolve(edited)));
	}

	@Test
	void archiveAndDirectoryLanguageOriginsResolveTheActualFiles() throws IOException {
		Path archive = root.resolve("names.zip");
		zip(archive, Map.of(LANGUAGE, TRANSLATION));
		write(root.resolve(LANGUAGE), TRANSLATION);
		Path forge = root.resolve("forge");
		write(forge.resolve(LANGUAGE), TRANSLATION);
		try (var resources = new MultiPackResourceManager(PackType.CLIENT_RESOURCES, List.of(
				new FilePackResources("file/names.zip", archive.toFile(), false),
				new net.minecraftforge.resource.PathPackResources("file/forge", false, forge),
				new PathPackResources("file/local", root, false)))) {
			var candidates = BeeDesignerOrigins.languages(resources, BeeDesignerDocument.create(BEE), List.of("en_us"));
			var found = BeeDesignerOrigins.locate(new BeeDesignerOrigins.Snapshot(candidates, List.of(), Set.of(), 1, false), List.of());
			assertTrue(found.stream().anyMatch(entry -> archive.equals(entry.file()) && LANGUAGE.equals(entry.archiveEntry())));
			assertTrue(found.stream().anyMatch(entry -> root.resolve(LANGUAGE).equals(entry.file()) && entry.archiveEntry().isEmpty()));
			assertTrue(found.stream().anyMatch(entry -> forge.resolve(LANGUAGE).equals(entry.file()) && entry.archiveEntry().isEmpty()));
		}
	}

	private static JsonObject json(String raw) {
		return JsonParser.parseString(raw).getAsJsonObject();
	}

	private static void write(Path path, String contents) throws IOException {
		Files.createDirectories(path.getParent());
		Files.writeString(path, contents);
	}

	private static void zip(Path file, Map<String, String> entries) throws IOException {
		Files.createDirectories(file.getParent());
		try (var output = new ZipOutputStream(Files.newOutputStream(file))) {
			for (var entry : entries.entrySet()) {
				output.putNextEntry(new ZipEntry(entry.getKey()));
				output.write(entry.getValue().getBytes(StandardCharsets.UTF_8));
				output.closeEntry();
			}
		}
	}
}
