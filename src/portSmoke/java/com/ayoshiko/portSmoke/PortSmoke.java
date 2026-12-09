package com.ayoshiko.portSmoke;
import com.ayoshiko.productivebeesgenesis.apiary.BeeNbtHelper;
import com.ayoshiko.productivebeesgenesis.apiary.BeeProductivityGene;
import com.ayoshiko.productivebeesgenesis.api.resource.*;
import com.ayoshiko.productivebeesgenesis.apiary.BeeSpawnEggHelper;
import com.ayoshiko.productivebeesgenesis.apiary.TileEntityMekApiary;
import com.ayoshiko.productivebeesgenesis.init.ModBlocks;
import com.ayoshiko.productivebeesgenesis.mek.PbRecipeContext;
import com.ayoshiko.productivebeesgenesis.mek.TileEntityMekCentrifuge;
import com.ayoshiko.productivebeesgenesis.util.CentrifugeRecipeIndex;
import com.ayoshiko.productivebeesgenesis.port.*;
import com.ayoshiko.productivebeesgenesis.resource.*;
import com.google.gson.*;
import cy.jdkdigital.productivebees.init.ModItems;
import io.netty.buffer.Unpooled;
import mekanism.api.DataHandlerUtils;
import mekanism.api.NBTConstants;
import mekanism.common.tile.base.TileEntityMekanism;
import net.minecraft.core.*;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.TicketType;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.TagKey;
import net.minecraft.world.inventory.TransientCraftingContainer;
import net.minecraft.world.item.*;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.common.Mod;
import java.nio.file.*;
import java.util.*;

/** Separate development mod: none of these classes or fixtures enter the release JAR. */
@Mod("genesis_port_smoke")
public final class PortSmoke {
 private static final int MAX_FUNCTIONAL_TICKS = 2_400;
 private static final int MAX_RECIPE_INDEX_WAIT_TICKS = 200;
 private static final int MAX_CHUNK_UNLOAD_TICKS = 400;
 private static final int FORCED_TICKET_DISTANCE = 2;
 private static final ResourceLocation IRON_BEE = new ResourceLocation("productivebees", "iron");
 private static final ResourceLocation IRON_CENTRIFUGE_RECIPE =
         new ResourceLocation("productivebees", "centrifuge/raw_materials/honeycomb_iron");

 private final JsonObject report = new JsonObject();
 private final JsonArray checks = new JsonArray();
 private MinecraftServer smokeServer;
 private ServerLevel smokeLevel;
 private BlockPos smokeOrigin;
 private TileEntityMekApiary smokeApiary;
 private TileEntityMekCentrifuge smokeCentrifuge;
 private int functionalTicks;
 private int recipeIndexWaitTicks;
 private int unloadTicks;
 private boolean awaitingRecipeIndex;
 private boolean awaitingRuntimeChecks;
 private boolean awaitingChunkUnload;

 public PortSmoke(){
  report.add("checks", checks);
  MinecraftForge.EVENT_BUS.addListener(this::started);
  MinecraftForge.EVENT_BUS.addListener(this::onServerTick);
 }
 private static void check(boolean value,String message){if(!value)throw new AssertionError(message);}
 private void started(ServerStartedEvent event){
  var server=event.getServer();var level=server.overworld();BlockPos pos=new BlockPos(0,110,0);
  try {
   check(!ResourceRuntime.recipes(server).forBee(new ResourceLocation("productivebees:iron")).isEmpty(),"Resource recipe was not loaded from the 1.20 datapack directory");checks.add("native resource recipe registration and datapack loading");
   check(server.getAdvancements().getAdvancement(new ResourceLocation("productivebeesgenesis:recipes/gene_type_only_upgrade"))!=null,"Upgrade advancement did not load");checks.add("native upgrade recipes and advancements");
   var document=com.ayoshiko.productivebeesgenesis.authoring.BeeDesignerReader.snapshot(server,new ResourceLocation("productivebees:iron")).document();
   com.ayoshiko.productivebeesgenesis.authoring.BeeDesignerCompiler.validate(document,server);
   var exported=com.ayoshiko.productivebeesgenesis.authoring.BeeDesignerCompiler.files(Map.of("productivebees:iron",document.toString()));
   check(exported.keySet().stream().noneMatch(path->path.contains("/recipe/"))&&exported.keySet().stream().anyMatch(path->path.contains("/recipes/")),"Designer exported the wrong recipe directory");checks.add("existing 1.20 bee authoring, validation and datapack export");
   reviewRegressions(server, document, checks);
   var id=new ResourceLocation("genesis_port_smoke:network");
   var source=JsonParser.parseString("{\"bee\":\"productivebees:iron\",\"outputs\":[{\"kind\":\"energy\",\"energy_type\":\"FE\",\"amount\":\"64\"}]}").getAsJsonObject();
   var recipe=ResourceProductionRecipe.SERIALIZER.fromJson(id,source);
   var buffer=new FriendlyByteBuf(Unpooled.buffer());
   try{ResourceProductionRecipe.SERIALIZER.toNetwork(buffer,recipe);var decoded=ResourceProductionRecipe.SERIALIZER.fromNetwork(id,buffer);check(recipe.equals(decoded)&&decoded.getId().equals(id)&&buffer.readableBytes()==0,"Recipe network round-trip lost identity or data");}finally{buffer.release();}checks.add("native FriendlyByteBuf recipe round trip");
   for(int chance:new int[]{-1,0,1,49,99}){var json=JsonParser.parseString("{\"type\":\"productivebees:advanced_beehive\",\"results\":[{\"chance\":"+chance+"}]}").getAsJsonObject();var nativeAgain=ForgeJsonRecipes.toForge(ForgeJsonRecipes.toPortable(json));check(nativeAgain.getAsJsonArray("results").get(0).getAsJsonObject().get("chance").getAsInt()==chance,"PB inclusive chance changed");}checks.add("PB 12 inclusive probability conversion");
   var stack=new ItemStack(Items.DIAMOND,7);stack.getOrCreateTag().putString("port_test","preserved");stack.getOrCreateTag().putInt("typed_integer",1);stack.getOrCreateTag().putLong("typed_long",1L);var copy=ForgeItemStackCodec.read(ForgeItemStackCodec.write(stack));check(ItemStack.matches(stack,copy),"Stack codec lost count or NBT");checks.add("item count and native NBT round trip");
   var inventory=new net.minecraftforge.items.ItemStackHandler(3);inventory.setStackInSlot(0,new ItemStack(Items.GOLD_INGOT,3));
   var plan=PbLocalOutputPlan.prepare(inventory,()->new int[]{1,2},List.of(new ItemStack(Items.DIAMOND,65)));
   check(plan!=null&&inventory.getStackInSlot(1).isEmpty(),"Output planning mutated the inventory");plan.commit(()->{});
   check(inventory.getStackInSlot(0).getCount()==3&&inventory.getStackInSlot(1).getCount()+inventory.getStackInSlot(2).getCount()==65,"Local output commit lost items");checks.add("local mixed output planning and commit");
   level.getChunkAt(pos);level.setBlockAndUpdate(pos,ModBlocks.MEK_APIARY.get().defaultBlockState());var host=level.getBlockEntity(pos);
   ((mekanism.common.lib.security.ISecurityTile)host).setOwnerUUID(UUID.randomUUID());var state=ResourceHiveHost.ensureMechanical(host);check(state!=null,"Mechanical resource host was not bound");
   var reservation=ResourceHostApi.reservePrepared(host,new ResourceLocation("productivebees:iron"),1,1,0,sample->new CompoundTag());check(reservation.isPresent(),"Resource reservation was rejected");try(var transaction=reservation.orElseThrow()){transaction.execute(()->{});}
   check(state.account(host).available().getOrDefault(ResourceTypes.FE,0L)==64,"Production did not credit the account exactly once");
   state.setNativeOutput(host,ResourceNativeType.ENERGY,ResourceSideConfig.ALL_SIDES,false);
   var energy=host.getCapability(ForgeCapabilities.ENERGY,Direction.NORTH).orElseThrow(()->new AssertionError("Native FE output missing"));
   check(energy.getEnergyStored()==64,"Native capability returned the work battery instead of resource FE");check(energy.extractEnergy(13,true)==13&&energy.getEnergyStored()==64,"Simulation debited FE");check(energy.extractEnergy(13,false)==13&&energy.getEnergyStored()==51,"Native FE extraction lost or duplicated credit");checks.add("resource reservation, account credit and Forge FE capability");
   ApiaryUpgradePortSmoke.verifyRedstoneStateSurvivesUpgrade(server,level,pos);checks.add("apiary redstone state survives a live Mekanism tier upgrade");
   if(ModList.get().isLoaded("useless_mod")){
    var manager=com.sorrowmist.useless.content.recipe.AlloyFurnaceRecipeManager.getInstance();
    var adapter=manager.getRegisteredAdapters().stream().filter(a->manager.getAdapterSourceId(a).equals("productivebeesgenesis")).findFirst().orElseThrow(()->new AssertionError("Local Useless adapter was not registered"));
    var bridge=(com.ayoshiko.productivebeesgenesis.mek.ae2.UselessResourceRecipes.Centrifuging)adapter;
    check(bridge.getGeneratedRecipes(level).size()>0,"Useless RecipeHolder source enumeration failed");checks.add("Useless 20.2.5.6 adapter registration and source enumeration");
    var nativeKey=appeng.api.stacks.AEItemKey.of(Items.DIAMOND);var key=ResourceKey.aeKey(nativeKey.getType().getId(),nativeKey.getId(),nativeKey.toTag());
    var conversion=new ResourceCentrifugeRecipe(new ResourceLocation("productivebees:iron"),List.of(new ResourceProductionRecipe.Output(key,4,1)),20,false);
    var converted=bridge.convertAll(new com.sorrowmist.useless.compat.forge1201.recipe.RecipeHolder<>(new ResourceLocation("genesis_port_smoke:useless"),conversion),level);
    check(converted.size()==2&&converted.stream().allMatch(result->result.keyOutputs().stream().anyMatch(output->output.what().equals(nativeKey)&&output.amount()>0)),"Useless native ME outputs could not be built");checks.add("Useless comb/block recipe construction with native ME outputs");
   }
   smokeServer = server;
   smokeLevel = level;
   awaitingRecipeIndex = true;
  }catch(Throwable error){
   fail(server, error);
  }
 }

 private void prepareRuntimeChecks(MinecraftServer server, ServerLevel level) {
  smokeServer = server;
  smokeLevel = level;
  smokeOrigin = new BlockPos(320, 110, 320);
  ChunkPos testChunk = new ChunkPos(smokeOrigin);
  level.getChunkSource().addRegionTicket(TicketType.FORCED, testChunk,
          FORCED_TICKET_DISTANCE, testChunk);
  level.getChunkAt(smokeOrigin);

  BlockPos apiaryPosition = smokeOrigin;
  check(level.setBlockAndUpdate(apiaryPosition, ModBlocks.MEK_APIARY.get().defaultBlockState()),
          "Registered apiary block could not be placed in the runtime test chunk");
  check(level.getBlockEntity(apiaryPosition) instanceof TileEntityMekApiary,
          "Registered apiary block did not create its real block entity");
  smokeApiary = (TileEntityMekApiary) level.getBlockEntity(apiaryPosition);

  TagKey<net.minecraft.world.level.block.Block> ironFlowers = TagKey.create(Registries.BLOCK,
          new ResourceLocation("productivebees", "flowers/ferric_flowers"));
  check(Blocks.IRON_BLOCK.defaultBlockState().is(ironFlowers),
          "The current Productive Bees data no longer lists an iron block as an iron-bee flower");
  smokeApiary.getFeederSlots().get(0).setStack(new ItemStack(Items.IRON_BLOCK));

  ItemStack spawnEgg = new ItemStack(ModItems.CONFIGURABLE_SPAWN_EGG.get());
  CompoundTag beeType = new CompoundTag();
  beeType.putString("type", IRON_BEE.toString());
  spawnEgg.addTagElement("EntityTag", beeType);
  check(IRON_BEE.equals(BeeSpawnEggHelper.getBeeType(spawnEgg)),
          "The registered Productive Bees configurable spawn egg did not resolve the iron bee");
  smokeApiary.getCageInSlot().setStack(spawnEgg);
  check(receiveEnergy(smokeApiary) > 0,
          "The registered apiary refused energy through every real Forge energy side");

  BlockPos centrifugePosition = smokeOrigin.offset(2, 0, 0);
  check(level.setBlockAndUpdate(centrifugePosition, ModBlocks.MEK_CENTRIFUGE.get().defaultBlockState()),
          "Registered centrifuge block could not be placed in the runtime test chunk");
  check(level.getBlockEntity(centrifugePosition) instanceof TileEntityMekCentrifuge,
          "Registered centrifuge block did not create its real block entity");
  smokeCentrifuge = (TileEntityMekCentrifuge) level.getBlockEntity(centrifugePosition);
  var ironRecipe = level.getRecipeManager().byKey(IRON_CENTRIFUGE_RECIPE)
          .orElseThrow(() -> new AssertionError("The pinned Productive Bees iron-comb centrifuge recipe did not load"));
  check(!ironRecipe.getIngredients().isEmpty(), "The iron-comb centrifuge recipe has no item ingredient");
  var ironCombIngredient = ironRecipe.getIngredients().get(0);
  ItemStack[] recipeInputs = ironCombIngredient.getItems();
  check(recipeInputs.length > 0, "The iron-comb centrifuge ingredient has no example item");
  ItemStack comb = recipeInputs[0].copy();
  report.addProperty("centrifugeRecipeInput", comb.toString());
  report.addProperty("centrifugeRecipeInputMatches", ironCombIngredient.test(comb));
  report.addProperty("centrifugeRecipeIndexContainsIronBee", CentrifugeRecipeIndex.get(IRON_BEE) != null);
  report.addProperty("centrifugeAcceptsRecipeInput", smokeCentrifuge.containsRecipe(comb));
  check(smokeCentrifuge.containsRecipe(comb),
          "The registered centrifuge rejected the loaded iron recipe's own input example");
  smokeCentrifuge.inputSlot(0).setStack(comb);
  check(smokeCentrifuge.inputSlot(0).getStack().getCount() == 1,
          "The registered centrifuge rejected the loaded iron configurable honeycomb input");
  check(receiveEnergy(smokeCentrifuge) > 0,
          "The registered centrifuge refused energy through every real Forge energy side");

  report.addProperty("runtimeProfile", "Forge registered blocks, Productive Bees iron recipe, server tickers");
  report.addProperty("runtimeChunk", smokeOrigin.toShortString());
  awaitingRuntimeChecks = true;
 }

 private void onServerTick(TickEvent.ServerTickEvent event) {
  if (event.phase != TickEvent.Phase.END || smokeServer == null || event.getServer() != smokeServer) return;
  try {
   if (awaitingRecipeIndex) {
    if (!CentrifugeRecipeIndex.isCurrent(smokeServer.getRecipeManager())) {
     recipeIndexWaitTicks++;
     if (recipeIndexWaitTicks >= MAX_RECIPE_INDEX_WAIT_TICKS) {
      throw new AssertionError("Centrifuge recipe index was not published after "
              + MAX_RECIPE_INDEX_WAIT_TICKS + " server ticks");
     }
     return;
    }
    awaitingRecipeIndex = false;
    report.addProperty("recipeIndexReadyAfterTicks", recipeIndexWaitTicks);
    checks.add("centrifuge recipe index published for the server RecipeManager before runtime machine checks");
    prepareRuntimeChecks(smokeServer, smokeLevel);
    return;
   }

   if (awaitingRuntimeChecks) {
    functionalTicks++;
    if (!report.has("apiaryRuntimePassed") && hasIronCombOutput(smokeApiary)) {
     check(smokeApiary.getBeeSlot(0).getBeeData() != null,
             "Apiary produced an iron comb without retaining its actual bee slot data");
     report.addProperty("apiaryRuntimePassed", true);
     report.addProperty("apiaryRuntimeTicks", functionalTicks);
     checks.add("registered iron-bee insertion, ferric flower feeding, server-ticked apiary comb production");
    }
    if (!report.has("centrifugeRuntimePassed") && smokeCentrifuge.fluidOutputTank().getFluidAmount() >= 50) {
     check(smokeCentrifuge.fluidOutputTank().getFluid().getAmount() >= 50,
             "Iron-comb centrifuge fluid output did not retain the recipe amount");
     check(smokeCentrifuge.inputSlot(0).getStack().isEmpty(),
             "Centrifuge produced fluid without consuming the recipe input");
     report.addProperty("centrifugeRuntimePassed", true);
     report.addProperty("centrifugeRuntimeTicks", functionalTicks);
     checks.add("registered iron-comb recipe processed by the real centrifuge server ticker");
    }
    if (report.has("apiaryRuntimePassed") && report.has("centrifugeRuntimePassed")) {
     smokeServer.saveEverything(true, true, true);
     ChunkPos testChunk = new ChunkPos(smokeOrigin);
     smokeLevel.getChunkSource().removeRegionTicket(TicketType.FORCED, testChunk,
             FORCED_TICKET_DISTANCE, testChunk);
     awaitingRuntimeChecks = false;
     awaitingChunkUnload = true;
     return;
    }
    if (functionalTicks >= MAX_FUNCTIONAL_TICKS) {
     throw new AssertionError("Timed out waiting for real apiary and centrifuge output after "
             + MAX_FUNCTIONAL_TICKS + " server ticks. Current apiary bee state="
             + smokeApiary.getBeeSlot(0).getState() + ", centrifuge fluid="
             + smokeCentrifuge.fluidOutputTank().getFluidAmount());
    }
    return;
   }

   if (awaitingChunkUnload) {
    unloadTicks++;
    if (!smokeLevel.hasChunkAt(smokeOrigin)) {
     smokeLevel.getChunkAt(smokeOrigin);
     check(smokeLevel.getBlockEntity(smokeOrigin) instanceof TileEntityMekApiary,
             "Saved apiary block entity did not reload from its world chunk");
     check(smokeLevel.getBlockEntity(smokeOrigin.offset(2, 0, 0)) instanceof TileEntityMekCentrifuge,
             "Saved centrifuge block entity did not reload from its world chunk");
     smokeApiary = (TileEntityMekApiary) smokeLevel.getBlockEntity(smokeOrigin);
     smokeCentrifuge = (TileEntityMekCentrifuge) smokeLevel.getBlockEntity(smokeOrigin.offset(2, 0, 0));
     check(smokeApiary.getBeeSlot(0).getBeeData() != null && hasIronCombOutput(smokeApiary),
             "Apiary bee identity or produced comb was lost through world chunk save/reload");
     check(smokeCentrifuge.fluidOutputTank().getFluidAmount() >= 50,
             "Centrifuge recipe fluid output was lost through world chunk save/reload");
     checks.add("apiary bee/output and centrifuge fluid survive world chunk save, unload and reload");
     awaitingChunkUnload = false;
     finish(smokeServer);
     return;
    }
    if (unloadTicks >= MAX_CHUNK_UNLOAD_TICKS) {
     throw new AssertionError("Runtime test chunk remained loaded after save for "
             + MAX_CHUNK_UNLOAD_TICKS + " server ticks, so disk-backed reload could not be verified");
    }
   }
  } catch (Throwable error) {
   fail(smokeServer, error);
  }
 }

 private static int receiveEnergy(TileEntityMekanism machine) {
  for (Direction side : Direction.values()) {
   var capability = machine.getCapability(ForgeCapabilities.ENERGY, side);
   if (capability.isPresent()) {
    int accepted = capability.orElseThrow(() -> new AssertionError("Forge energy capability disappeared"))
            .receiveEnergy(1_000_000, false);
    if (accepted > 0) return accepted;
   }
  }
  return 0;
 }

 private static boolean hasIronCombOutput(TileEntityMekApiary apiary) {
  for (var slot : apiary.getOutputSlots()) {
   ItemStack output = slot.getStack();
   CompoundTag entityTag = output.getTagElement("EntityTag");
   if (output.is(ModItems.CONFIGURABLE_HONEYCOMB.get()) && entityTag != null
           && IRON_BEE.toString().equals(entityTag.getString("type"))) return true;
  }
  return false;
 }

 private void finish(MinecraftServer server) {
  report.addProperty("passed", true);
  report.addProperty("failure", (String) null);
  System.out.println("PBG_PORT_SMOKE_PASSED " + checks);
  writeReportAndHalt(server);
 }

 private void fail(MinecraftServer server, Throwable error) {
  report.addProperty("passed", false);
  report.addProperty("failure", error.toString());
  error.printStackTrace();
  System.out.println("PBG_PORT_SMOKE_FAILED " + error);
  writeReportAndHalt(server);
 }

 private void writeReportAndHalt(MinecraftServer server) {
  try {
   Files.writeString(Path.of("port-smoke-result.json"),
           new GsonBuilder().setPrettyPrinting().create().toJson(report));
  } catch (Exception error) {
   error.printStackTrace();
  }
  server.halt(false);
 }

 private static void reviewRegressions(MinecraftServer server, JsonObject document, JsonArray checks) {
  RecipeManager manager = server.getRecipeManager();
  String id = document.getAsJsonObject("recipes").keySet().iterator().next();
  Recipe<?> recipe = manager.byKey(new ResourceLocation(id)).orElseThrow();
  JsonObject raw = ForgeRecipeCodecs.source(manager, recipe);
  check(raw != null, "No source JSON attached to the loaded recipe");
  Recipe<?> replacement = RecipeManager.fromJson(recipe.getId(), raw);
  check(ForgeRecipeCodecs.source(manager, replacement) == null, "Same-id recipe inherited another recipe's source");
  check(com.ayoshiko.productivebeesgenesis.authoring.BeeDesignerReader.unchanged(server, document),
          "An untouched bee document was marked as changed");
  checks.add("editor source identity and unchanged document");

  CompoundTag bee = new CompoundTag();
  bee.putInt("bee_productivity", 3);
  bee.putInt("bee_behavior", 1);
  bee.putInt("bee_weather_tolerance", 2);
  check(BeeProductivityGene.readLevel(bee) == 3 && BeeNbtHelper.geneName(bee, "behavior").equals("behavior.nocturnal")
          && BeeNbtHelper.geneName(bee, "weather_tolerance").equals("weather_tolerance.any"), "PB12 gene values changed");
  checks.add("PB12 native productivity, day cycle and weather genes");

  var sourceBlock = ModBlocks.MEK_CENTRIFUGE.get();
  var sourceTile = (TileEntityMekanism) sourceBlock.newBlockEntity(BlockPos.ZERO, sourceBlock.defaultBlockState());
  PbRecipeContext source = (PbRecipeContext) sourceTile;
  source.inputSlot(0).deserializeNBT(slot(new ItemStack(Items.IRON_ORE, 13)));
  source.secondaryOutputSlot(0).deserializeNBT(slot(new ItemStack(Items.GOLD_NUGGET, 17)));
  ItemStack machine = new ItemStack(sourceBlock);
  machine.getOrCreateTagElement("BlockEntityTag").put(NBTConstants.ITEMS, DataHandlerUtils.writeContainers(sourceTile.getInventorySlots(null)));
  var upgrade = (com.ayoshiko.productivebeesgenesis.recipe.ApiaryShapedRecipe) ForgeRecipeCodecs.decode(JsonParser.parseString("""
          {"type":"productivebeesgenesis:apiary_shaped","pattern":["PP"],
           "key":{"P":{"item":"productivebeesgenesis:mek_centrifuge"}},
           "result":{"item":"productivebeesgenesis:basic_mek_centrifuge_factory"}}
          """).getAsJsonObject());
  NonNullList<ItemStack> ingredients = NonNullList.of(ItemStack.EMPTY, machine, new ItemStack(sourceBlock));
  var grid = new TransientCraftingContainer(null, 2, 1, ingredients);
  ItemStack upgraded = upgrade.assemble(grid, server.registryAccess());
  check(!upgraded.isEmpty(), "A centrifuge with inventory could not be crafted into a factory");
  var targetBlock = ModBlocks.BASIC_MEK_CENTRIFUGE_FACTORY.get();
  var targetTile = (TileEntityMekanism) targetBlock.newBlockEntity(BlockPos.ZERO, targetBlock.defaultBlockState());
  DataHandlerUtils.readContainers(targetTile.getInventorySlots(null),
          upgraded.getTagElement("BlockEntityTag").getList(NBTConstants.ITEMS, Tag.TAG_COMPOUND));
  PbRecipeContext target = (PbRecipeContext) targetTile;
  check(target.inputSlot(0).getStack().is(Items.IRON_ORE) && target.inputSlot(0).getCount() == 13
          && target.secondaryOutputSlot(0).getStack().is(Items.GOLD_NUGGET) && target.secondaryOutputSlot(0).getCount() == 17,
          "Centrifuge inventory moved to the wrong factory lane");
  CompoundTag capabilities = new CompoundTag();
  capabilities.put("productivebeesgenesis:resource_host", resourceBinding());
  ingredients.get(1).getOrCreateTagElement("BlockEntityTag").put("ForgeCaps", capabilities);
  check(upgrade.assemble(grid, server.registryAccess()).isEmpty(), "A second input's resource account would be lost");
  checks.add("centrifuge upgrade inventory lanes and resource binding protection");
 }

 private static CompoundTag slot(ItemStack stack) {
  CompoundTag nbt = new CompoundTag();
  nbt.put(NBTConstants.ITEM, stack.save(new CompoundTag()));
  return nbt;
 }

 private static CompoundTag resourceBinding() {
  CompoundTag binding = new CompoundTag();
  binding.putInt("version", 1);
  binding.putUUID("source", UUID.randomUUID());
  binding.putLong("generation", 1);
  return binding;
 }
}
