package com.ayoshiko.portSmoke;

import com.ayoshiko.productivebeesgenesis.authoring.BeeDesignerCompiler;
import com.ayoshiko.productivebeesgenesis.authoring.BeeDesignerDocument;
import com.ayoshiko.productivebeesgenesis.authoring.BeeDesignerMachineRecipes;
import com.ayoshiko.productivebeesgenesis.authoring.BeeDesignerReader;
import com.ayoshiko.productivebeesgenesis.authoring.BeeDesignerSources;
import com.ayoshiko.productivebeesgenesis.port.ForgeRecipeCodecs;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import cy.jdkdigital.productivebees.common.recipe.BeeBreedingRecipe;
import cy.jdkdigital.productivebees.common.recipe.BeeConversionRecipe;
import cy.jdkdigital.productivebees.setup.BeeReloadListener;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;

import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Exercise the actual asynchronous installer, PB12 reload and journal on a new smoke world. */
final class DesignerPublicationPortSmoke {
    private static final ResourceLocation BEE = ResourceLocation.parse("genesis_port_smoke:designer_amber");
    private static final ResourceLocation DEFINITION = ResourceLocation.parse("genesis_port_smoke:metals/designer_amber");
    private static final ResourceLocation BREED = ResourceLocation.parse("genesis_port_smoke:designer/breeding");
    private static final ResourceLocation CONVERT = ResourceLocation.parse("genesis_port_smoke:designer/conversion");
    static final ResourceLocation MACHINE = ResourceLocation.parse("genesis_port_smoke:designer/machine");
    static final ResourceLocation MACHINE_TYPE = ResourceLocation.parse("mbd2:genesis_egg_press");
    private static final boolean MBD = Boolean.getBoolean("genesis.smoke.mbd");
    private static final String PREFIX = "file/pbg-bee-designer-";
    private static final String PACKAGE = BeeDesignerCompiler.class.getPackageName() + ".";
    private final UUID owner = UUID.randomUUID();
    private Object publication;
    private int ticks;
    private int revision;
    private String firstPack;
    private String activePack;
    private long generation;
    private JsonObject applied;
    private String failure;
    private BooleanSupplier machine;

    boolean advance(MinecraftServer server, JsonArray checks) throws Exception {
        if (!Boolean.getBoolean("genesis.smoke.designer")) return true;
        check(server.isSameThread(), "Designer checks require the game thread");
        if (machine != null) return machine.getAsBoolean();
        if (publication == null) {
            check(server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().getFileName().toString().equals("pbg-port-smoke")
                    && BeeDesignerSources.managed.isEmpty() && !BeeReloadListener.INSTANCE.getData().containsKey(BEE.toString())
                    && server.getPackRepository().getSelectedIds().stream().noneMatch(id -> id.startsWith(PREFIX)),
                    "Refusing to publish outside a new unmanaged smoke world");
            publication = open(server);
            return false;
        }
        JsonObject status = (JsonObject) method(publication.getClass(), "status").invoke(publication);
        check(++ticks < 900, "Designer publication timed out: " + status);
        check(failure == null && !status.get("uncertain").getAsBoolean(), "Designer failed: " + failure + " " + status);
        if (status.get("busy").getAsBoolean()) return false;
        check(status.get("ready").getAsBoolean(), "Designer failed to become ready: " + status);
        if (revision == 0) {
            check("idle".equals(status.get("phase").getAsString()), "Unexpected initial journal: " + status);
            publish(server, document(), "new");
            firstPack = activePack;
            return false;
        }
        check("committed".equals(status.get("phase").getAsString()), "Designer journal did not commit: " + status);
        if (revision == 3) {
            verifySaved(server, checks);
            method(publication.getClass(), "stop").invoke(publication);
            checks.add("Designer reopened the committed journal and verified live resources");
            if (MBD) {
                var type = Class.forName(getClass().getPackageName() + ".MbdMachinePortSmoke");
                machine = (BooleanSupplier) type.getConstructor(MinecraftServer.class, JsonArray.class, ResourceLocation.class)
                        .newInstance(server, checks, BEE);
                return false;
            }
            return true;
        }
        check(applied != null && BeeDesignerSources.generation > generation, "Designer did not apply a new resource generation");
        var reopened = verifyLoaded(server, activePack, revision);
        check(BeeDesignerReader.unchanged(server, applied), "Reopened PB12 source no longer matches the applied document");
        if (revision == 1) {
            checks.add("Designer installed a nested PB12 definition, named genes, breeding and conversion recipes through a real reload");
            var before = reopened.deepCopy();
            reopened.getAsJsonObject("recipes").getAsJsonObject(CONVERT.toString()).addProperty("chance", 0.73);
            reopened.getAsJsonObject("definition").getAsJsonObject("attributes").addProperty("productivity", "productivity.very_high");
            reopened.getAsJsonObject("names").addProperty("en_us", "Revised Amber Bee");
            check(BeeDesignerReader.unchanged(server, before) && !BeeDesignerReader.unchanged(server, reopened),
                    "Designer failed to distinguish original and edited inputs");
            publish(server, reopened, before.get("baseline").getAsString());
            return false;
        }
        String old = firstPack.substring("file/".length());
        var root = server.getWorldPath(LevelResource.ROOT);
        check(!Files.exists(root.resolve("datapacks").resolve(old))
                && Files.mismatch(root.resolve("productivebeesgenesis/bee_designer/archive").resolve(old),
                root.resolve("productivebeesgenesis/bee_designer/revisions").resolve(old)) == -1,
                "The previous designer revision was not archived intact");
        checks.add("Second designer reload replaced the gene and probability, preserved recipe IDs and archived the first ZIP unchanged");
        method(publication.getClass(), "stop").invoke(publication);
        publication = open(server);
        revision = 3;
        return false;
    }

    // Keep package-private publication state out of the public mod API and avoid split packages.
    private static Object open(MinecraftServer server) throws ReflectiveOperationException {
        var constructor = Class.forName(PACKAGE + "BeeDesignerPublication").getDeclaredConstructor(MinecraftServer.class, Runnable.class);
        constructor.setAccessible(true);
        return constructor.newInstance(server, (Runnable) () -> {});
    }

    private void publish(MinecraftServer server, JsonObject document, String baseline) throws Exception {
        BeeDesignerCompiler.validate(document, server);
        var documents = Map.of(BEE.toString(), document.toString());
        var files = BeeDesignerCompiler.files(documents);
        Class<?> identity = Class.forName(PACKAGE + "BeeDesignerOperation");
        UUID token = UUID.randomUUID();
        Object operation = method(identity, "create", UUID.class, UUID.class, String.class, String.class, Map.class, Map.class)
                .invoke(null, token, owner, BeeDesignerDocument.fingerprint(document), "apply", Map.of(BEE.toString(), baseline), documents);
        revision++;
        activePack = PREFIX + token + ".zip";
        generation = BeeDesignerSources.generation;
        applied = null;
        method(publication.getClass(), "start", JsonObject.class, Map.class, boolean.class, identity,
                BooleanSupplier.class, BooleanSupplier.class, Consumer.class, Consumer.class, Consumer.class)
                .invoke(publication, document, files, false, operation, (BooleanSupplier) server::isRunning,
                        (BooleanSupplier) () -> BeeDesignerSources.generation == generation,
                        (Consumer<Path>) path -> failure = "Unexpected export: " + path,
                        (Consumer<JsonObject>) result -> applied = result,
                        (Consumer<String>) message -> failure = message);
    }

    private static Method method(Class<?> owner, String name, Class<?>... parameters) throws NoSuchMethodException {
        Method method = owner.getDeclaredMethod(name, parameters);
        method.setAccessible(true);
        return method;
    }

    private static JsonObject document() {
        var document = BeeDesignerDocument.create(BEE.toString());
        document.addProperty("definition_path", DEFINITION.toString());
        document.getAsJsonObject("names").addProperty("en_us", "Amber Bee");
        document.getAsJsonObject("names").addProperty("zh_cn", "琥珀蜂");
        var attributes = new JsonObject();
        attributes.addProperty("productivity", "productivity.high");
        attributes.addProperty("behavior", "behavior.nocturnal");
        document.getAsJsonObject("definition").add("attributes", attributes);
        var recipes = document.getAsJsonObject("recipes");
        recipes.add(BREED.toString(), JsonParser.parseString("""
                {"type":"productivebees:bee_breeding","parent1":"productivebees:iron","parent2":"productivebees:redstone",
                 "offspring":"genesis_port_smoke:designer_amber","conditions":[{"type":"forge:mod_loaded","modid":"productivebees"}]}
                """));
        recipes.add(CONVERT.toString(), JsonParser.parseString("""
                {"type":"productivebees:bee_conversion","source":"productivebees:iron","item":{"item":"minecraft:amethyst_shard"},
                 "result":"genesis_port_smoke:designer_amber","chance":0.37}
                """));
        if (MBD) {
            var machine = BeeDesignerMachineRecipes.create(BeeDesignerMachineRecipes.Host.MBD2,
                    MACHINE_TYPE.toString(), MACHINE_TYPE.toString(), BEE.toString());
            machine.getAsJsonObject("outputs").getAsJsonArray("item").get(0).getAsJsonObject()
                    .getAsJsonObject("content").addProperty("count", 2);
            recipes.add(MACHINE.toString(), machine);
        }
        return document;
    }

    static void verifySaved(MinecraftServer server, JsonArray checks) throws Exception {
        var world = server.getWorldPath(LevelResource.ROOT);
        var root = world.resolve("productivebeesgenesis/bee_designer");
        var journal = JsonParser.parseString(Files.readString(root.resolve("operation.json"))).getAsJsonObject();
        String filename = journal.get("revision").getAsString();
        String pack = "file/" + filename;
        check(pack.equals(PREFIX + UUID.fromString(journal.get("token").getAsString()) + ".zip")
                && "committed".equals(journal.get("phase").getAsString())
                && Files.mismatch(root.resolve("revisions").resolve(filename), world.resolve("datapacks").resolve(filename)) == -1,
                "The designer journal and installed ZIP disagree");
        verifyLoaded(server, pack, 2);
        var managed = JsonParser.parseString(BeeDesignerSources.managed.get(BEE.toString())).getAsJsonObject();
        check(BeeDesignerDocument.fingerprint(managed).equals(journal.getAsJsonObject("fingerprints").get(BEE.toString()).getAsString()),
                "Designer revision fingerprint does not match loaded data");
        checks.add("Designer retained the revised PB12 source, data pack and complete publication identity on disk");
    }

    private static JsonObject verifyLoaded(MinecraftServer server, String pack, int revision) {
        int gene = revision == 1 ? 2 : 3;
        int chance = revision == 1 ? 37 : 73;
        var selected = server.getPackRepository().getSelectedIds().stream().filter(id -> id.startsWith(PREFIX)).toList();
        check(selected.size() == 1 && selected.get(0).equals(pack) && pack.equals(BeeDesignerSources.sourcePacks.get(DEFINITION)),
                "Unexpected designer pack or definition source: " + selected);
        var data = BeeReloadListener.INSTANCE.getData(BEE.toString());
        check(data != null && data.getInt("productivity") == gene && data.getInt("behavior") == 1,
                "PB12 did not load the expected designer attributes: " + data);
        var manager = server.getRecipeManager();
        var breeding = manager.byKey(BREED).orElseThrow();
        var conversion = manager.byKey(CONVERT).orElseThrow();
        check(breeding instanceof BeeBreedingRecipe recipe && BEE.equals(recipe.offspring.get().getBeeType())
                && conversion instanceof BeeConversionRecipe other && BEE.equals(other.result.get().getBeeType()) && other.chance == chance,
                "Unexpected live PB12 breeding or conversion");
        var source = ForgeRecipeCodecs.source(manager, breeding);
        check(source.getAsJsonArray("offspring").size() == 1 && BEE.toString().equals(source.getAsJsonArray("offspring").get(0).getAsString())
                && source.getAsJsonArray("conditions").size() == 1 && source.get("productivebeesgenesis:designer_recipe").getAsBoolean(),
                "Native PB12 recipe lost its source, conditions or offspring");
        var snapshot = BeeDesignerReader.snapshot(server, BEE);
        var expected = MBD ? Set.of(BREED.toString(), CONVERT.toString(), MACHINE.toString()) : Set.of(BREED.toString(), CONVERT.toString());
        check(snapshot.sources().keySet().equals(expected)
                && snapshot.sources().values().stream().allMatch(resource -> resource.sourcePackId().equals(pack)),
                "Designer reimport selected the wrong recipe sources: " + snapshot.sources());
        var document = BeeDesignerReader.readSources(snapshot);
        var recipes = document.getAsJsonObject("recipes");
        if (MBD) {
            var metadata = document.getAsJsonObject("machine_sources").getAsJsonObject(MACHINE.toString());
            check(metadata.get("source_pack").getAsString().equals(pack) && metadata.get("source_sha256").getAsString().length() == 64
                    && metadata.get("host_version").getAsString().equals("1.0.40")
                    && BeeDesignerMachineRecipes.belongs(recipes.getAsJsonObject(MACHINE.toString()), BEE.toString()),
                    "MBD2 source or egg identity lost after reload: " + metadata);
        }
        check(document.get("definition_path").getAsString().equals(DEFINITION.toString())
                && document.getAsJsonObject("names").get("en_us").getAsString().equals(revision == 1 ? "Amber Bee" : "Revised Amber Bee")
                && document.getAsJsonObject("names").get("zh_cn").getAsString().equals("琥珀蜂")
                && recipes.getAsJsonObject(BREED.toString()).get("offspring").isJsonPrimitive()
                && BEE.toString().equals(recipes.getAsJsonObject(BREED.toString()).get("offspring").getAsString())
                && recipes.getAsJsonObject(CONVERT.toString()).get("chance").getAsDouble() == chance / 100.0
                && BeeDesignerReader.unchanged(server, document), "Reimport changed the designer contents: " + document);
        return document;
    }

    private static void check(boolean condition, String detail) {
        if (!condition) throw new AssertionError(detail);
    }
}
