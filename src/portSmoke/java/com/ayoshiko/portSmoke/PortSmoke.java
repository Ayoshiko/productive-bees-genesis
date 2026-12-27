package com.ayoshiko.portSmoke;
import com.ayoshiko.productivebeesgenesis.apiary.BeeNbtHelper;
import com.ayoshiko.productivebeesgenesis.apiary.BeeProductivityGene;
import com.ayoshiko.productivebeesgenesis.api.resource.*;
import com.ayoshiko.productivebeesgenesis.apiary.BeeSpawnEggHelper;
import com.ayoshiko.productivebeesgenesis.apiary.TileEntityMekApiary;
import com.ayoshiko.productivebeesgenesis.config.ModConfig;
import com.ayoshiko.productivebeesgenesis.init.ModBlocks;
import com.ayoshiko.productivebeesgenesis.mek.PbRecipeContext;
import com.ayoshiko.productivebeesgenesis.mek.TileEntityMekCentrifuge;
import com.ayoshiko.productivebeesgenesis.util.CentrifugeRecipeIndex;
import com.ayoshiko.productivebeesgenesis.util.RecipeReloadRetryManager;
import com.ayoshiko.productivebeesgenesis.port.*;
import com.ayoshiko.productivebeesgenesis.resource.*;
import com.google.gson.*;
import com.electronwill.nightconfig.core.CommentedConfig;
import cy.jdkdigital.productivebees.common.recipe.CentrifugeRecipe;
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
import net.minecraftforge.fml.config.ConfigTracker;
import java.nio.file.*;
import java.util.*;
import java.util.function.BooleanSupplier;

/** Separate development mod: none of these classes or fixtures enter the release JAR. */
@Mod("genesis_port_smoke")
public final class PortSmoke {
 private static final int MAX_FUNCTIONAL_TICKS = 2_400;
 private static final int MAX_RECIPE_INDEX_WAIT_TICKS = 200;
 private static final int MAX_CHUNK_UNLOAD_TICKS = 400;
 private static final BlockPos RUNTIME_ORIGIN = new BlockPos(320, 110, 320);
 private static final ResourceLocation IRON_BEE = new ResourceLocation("productivebees", "iron");
 private static final ResourceLocation RESOURCE_BEE = new ResourceLocation("productivebees", "diamond");
 private static final ResourceLocation IRON_CENTRIFUGE_RECIPE =
         new ResourceLocation("productivebees", "centrifuge/raw_materials/honeycomb_iron");

 private final JsonObject report = new JsonObject();
 private final JsonArray checks = new JsonArray();
 private MinecraftServer smokeServer;
 private ServerLevel smokeLevel;
 private BlockPos smokeOrigin;
 private TileEntityMekApiary smokeApiary;
 private TileEntityMekCentrifuge smokeCentrifuge;
 private TileEntityMekCentrifuge resourceCentrifuge;
 private final MyriadMachinePortSmoke myriad = new MyriadMachinePortSmoke();
 private int functionalTicks;
 private final DesignerPublicationPortSmoke designer = new DesignerPublicationPortSmoke();
 private BooleanSupplier poweredGrid;
 private BooleanSupplier jdteBioFactory;
 private BooleanSupplier jdteAcceleration;
 private int recipeIndexWaitTicks;
 private int unloadTicks;
 private boolean awaitingRecipeIndex;
 private boolean awaitingRuntimeChecks;
 private boolean awaitingChunkUnload;
 private boolean sawChunkUnload;

 public PortSmoke(){
  if (Boolean.getBoolean("genesis.smoke.scripts")) ScriptExamplePortSmoke.register();
  report.add("checks", checks);
  MinecraftForge.EVENT_BUS.addListener(this::started);
  MinecraftForge.EVENT_BUS.addListener(this::onServerTick);
  MinecraftForge.EVENT_BUS.addListener(this::onChunkUnload);
 }
 private void onChunkUnload(net.minecraftforge.event.level.ChunkEvent.Unload event) {
  if (awaitingChunkUnload && event.getLevel() == smokeLevel
          && event.getChunk().getPos().equals(new ChunkPos(smokeOrigin))) sawChunkUnload = true;
 }
 private static void check(boolean value,String message){if(!value)throw new AssertionError(message);}
 private void started(ServerStartedEvent event){
  var server=event.getServer();var level=server.overworld();BlockPos pos=new BlockPos(0,110,0);
  try {
   if (Boolean.getBoolean("genesis.smoke.reload")) {
    smokeLevel = level;
    smokeOrigin = RUNTIME_ORIGIN;
    verifySavedMachines();
    if (Boolean.getBoolean("genesis.smoke.designer")) DesignerPublicationPortSmoke.verifySaved(server, checks);
    checks.add("fresh server recovered saved bee, comb, honey and exact resource account from disk");
    finish(server);
    return;
   }
   check(!ResourceRuntime.recipes(server).forBee(RESOURCE_BEE).isEmpty(),"Resource recipe was not loaded from the 1.20 datapack directory");checks.add("native resource recipe registration and datapack loading");
   check(server.getAdvancements().getAdvancement(new ResourceLocation("productivebeesgenesis:recipes/gene_type_only_upgrade"))!=null,"Upgrade advancement did not load");checks.add("native upgrade recipes and advancements");
   var document=com.ayoshiko.productivebeesgenesis.authoring.BeeDesignerReader.snapshot(server,new ResourceLocation("productivebees:iron")).document();
   com.ayoshiko.productivebeesgenesis.authoring.BeeDesignerCompiler.validate(document,server);
   var exported=com.ayoshiko.productivebeesgenesis.authoring.BeeDesignerCompiler.files(Map.of("productivebees:iron",document.toString()));
   check(exported.keySet().stream().noneMatch(path->path.contains("/recipe/"))&&exported.keySet().stream().anyMatch(path->path.contains("/recipes/")),"Designer exported the wrong recipe directory");checks.add("existing 1.20 bee authoring, validation and datapack export");
   reviewRegressions(server, document, checks);
   CraftingSafetyPortSmoke.verify(level, checks);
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
   var reservation=ResourceHostApi.reservePrepared(host,RESOURCE_BEE,1,1,0,sample->new CompoundTag());check(reservation.isPresent(),"Resource reservation was rejected");try(var transaction=reservation.orElseThrow()){transaction.execute(()->{});}
   check(state.account(host).available().getOrDefault(ResourceTypes.FE,0L)==64,"Production did not credit the account exactly once");
   state.setNativeOutput(host,ResourceNativeType.ENERGY,ResourceSideConfig.ALL_SIDES,false);
   var energy=host.getCapability(ForgeCapabilities.ENERGY,Direction.NORTH).orElseThrow(()->new AssertionError("Native FE output missing"));
   check(energy.getEnergyStored()==64,"Native capability returned the work battery instead of resource FE");check(energy.extractEnergy(13,true)==13&&energy.getEnergyStored()==64,"Simulation debited FE");check(energy.extractEnergy(13,false)==13&&energy.getEnergyStored()==51,"Native FE extraction lost or duplicated credit");checks.add("resource reservation, account credit and Forge FE capability");
   if (ModList.get().isLoaded("projecte")) ProjectEPortSmoke.verify(level, pos, checks);
   if (Boolean.getBoolean("genesis.smoke.lightning")) {
    check(ModList.get().isLoaded("ae2lt"), "Missing AE2 Lightning Tech");
   }
   if (ModList.get().isLoaded("ae2lt")) LightningPortSmoke.verify(level, checks);
   if (Boolean.getBoolean("genesis.smoke.arsAir")) {
    check(ModList.get().isLoaded("ars_nouveau") && ModList.get().isLoaded("pneumaticcraft"), "Missing Ars or PneumaticCraft");
    ArsAirPortSmoke.verify(level, checks);
   } else if (!ModList.get().isLoaded("ars_nouveau") && !ModList.get().isLoaded("pneumaticcraft")) {
    MissingArsAirPortSmoke.verify(level, checks);
   }
   if (ModList.get().isLoaded("industrialforegoingsouls")) {
    check(level.setChunkForced(0, 0, true), "Soul test chunk was already force loaded");
    SoulPortSmoke.prepare(level);
   }
   ApiaryUpgradePortSmoke.verifyRedstoneStateSurvivesUpgrade(server,level,pos);checks.add("apiary redstone state survives a live Mekanism tier upgrade");
   boolean noAe2 = Boolean.getBoolean("genesis.smoke.noAe2");
   check(ModList.get().isLoaded("ae2") != noAe2 && ModList.get().isLoaded("useless_mod") != noAe2,
           "Unexpected AE2 or Useless runtime dependencies");
   if (noAe2) checks.add("dedicated server loaded without AE2 or Useless Mod");
   else UselessPortSmoke.verify(level, checks);
   smokeServer = server;
   smokeLevel = level;
   awaitingRecipeIndex = true;
  }catch(Throwable error){
   fail(server, error);
  }
 }

 private BooleanSupplier startJdte(String fixture, BlockPos position) throws ReflectiveOperationException {
  Class<?> type = Class.forName(getClass().getPackageName() + "." + fixture);
  return (BooleanSupplier) type.getDeclaredMethod("start", ServerLevel.class, BlockPos.class, JsonArray.class)
          .invoke(null, smokeLevel, position, checks);
 }

 private void prepareRuntimeChecks(MinecraftServer server, ServerLevel level) throws ReflectiveOperationException {
  smokeServer = server;
  smokeLevel = level;
  smokeOrigin = RUNTIME_ORIGIN;
  ChunkPos testChunk = new ChunkPos(smokeOrigin);
  // A raw region ticket does not keep block entities ticking after 300 ticks without players.
  check(level.setChunkForced(testChunk.x, testChunk.z, true), "Test chunk was already force loaded");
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
  check(ironRecipe instanceof CentrifugeRecipe, "The pinned iron recipe did not use the PB 12 centrifuge serializer");
  // PB 12 exposes its actual input here and inherits Recipe.getIngredients()'s empty default.
  var ironCombIngredient = ((CentrifugeRecipe) ironRecipe).ingredient;
  check(ironCombIngredient != null && !ironCombIngredient.isEmpty(), "The iron-comb recipe has no input");
  ItemStack[] recipeInputs = ironCombIngredient.getItems();
  check(recipeInputs.length > 0, "The iron-comb centrifuge ingredient has no example item");
  ItemStack comb = recipeInputs[0].copy();
  check(ironCombIngredient.test(comb) && IRON_BEE.equals(
          com.ayoshiko.productivebeesgenesis.util.PbDataComponents.getBeeType(comb)),
          "PB 12 iron recipe example lost the EntityTag bee type or failed its own ingredient");
  check(CentrifugeRecipeIndex.get(IRON_BEE) != null, "Iron bee missing from the published recipe index");
  check(ResourceRuntime.centrifugeAdmission(server, comb) == ResourceRuntime.CentrifugeAdmission.UNMANAGED,
          "Ordinary PB fixture is shadowed by a resource recipe");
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

  var resourcePos = smokeOrigin.offset(4, 0, 0);
  check(level.setBlockAndUpdate(resourcePos, ModBlocks.MEK_CENTRIFUGE.get().defaultBlockState()),
          "Resource centrifuge could not be placed");
  resourceCentrifuge = (TileEntityMekCentrifuge) level.getBlockEntity(resourcePos);
  var resourceComb = ResourceRuntime.recipes(server).centrifugeForBee(RESOURCE_BEE).value().input(false);
  check(ResourceRuntime.centrifugeAdmission(server, resourceComb) == ResourceRuntime.CentrifugeAdmission.READY
          && !resourceCentrifuge.containsRecipe(resourceComb), "Ownerless machine accepted a managed comb");
  resourceCentrifuge.setOwnerUUID(UUID.randomUUID());
  check(resourceCentrifuge.containsRecipe(resourceComb), "Owned machine rejected a managed comb");
  check(receiveEnergy(resourceCentrifuge) > 0, "Resource centrifuge refused work energy");
  var state = ResourceHiveHost.ensureMechanical(resourceCentrifuge);
  check(state != null, "Owned resource centrifuge failed to bind its account");
  check(!ResourceManualOutput.canReceiveNeighbor(resourceCentrifuge, ResourceTypes.FE),
          "Empty fixture unexpectedly had an FE receiver");
  // AE2 checks for a real route even with manual input. Leave automatic ejection off so
  // the account can be checked both after processing and after the chunk is reloaded.
  check(level.setBlockAndUpdate(resourcePos.east(), ModBlocks.MEK_CENTRIFUGE.get().defaultBlockState()),
          "Could not place the adjacent work battery");
  state.setNativeOutput(resourceCentrifuge, ResourceNativeType.ENERGY, ResourceSideConfig.ALL_SIDES, false);
  check(ResourceNativeOutput.canReceive(resourceCentrifuge, ResourceTypes.FE, Direction.EAST),
          "Adjacent work battery could not accept the resource FE output");
  check(state.account(resourceCentrifuge).available().isEmpty(), "New resource account was not empty");
  resourceCentrifuge.inputSlot(0).setStack(resourceComb);
  check(ItemStack.matches(resourceCentrifuge.inputSlot(0).getStack(), resourceComb)
          && resourceComb.getCount() == 1, "Diamond comb was not stored intact before the first tick");
  checks.add("ordinary PB and owner-gated resource centrifuge admission");
  myriad.place(level, smokeOrigin.offset(7, 0, 0));
  if (Boolean.getBoolean("genesis.smoke.poweredGrid")) {
   check(ModList.get().isLoaded("ae2"), "Missing AE2 for the powered grid fixture");
   poweredGrid = PoweredGridPortSmoke.start(level, smokeOrigin.offset(6, 3, 6), checks, report);
  }
  if (Boolean.getBoolean("genesis.smoke.jdte")) {
   for (String id : List.of("jdte", "justdirethings")) {
    var info = ModList.get().getModContainerById(id).orElseThrow().getModInfo();
    report.addProperty(id, info.getVersion().toString());
   }
   jdteBioFactory = startJdte("JdteBioFactorySmoke", smokeOrigin.offset(8, 10, 8));
   jdteAcceleration = startJdte("JdteAccelerationSmoke", smokeOrigin.offset(11, 10, 11));
  }

  report.addProperty("runtimeProfile", "Forge registered blocks, Productive Bees iron recipe, server tickers");
  report.addProperty("runtimeChunk", smokeOrigin.toShortString());
  awaitingRuntimeChecks = true;
 }

 // ConfigValue.set() on a live Forge config writes the entire TOML synchronously. Keep the
 // high-frequency tank mode changes on the server thread and away from the file watcher.
 private void verifyMachineVariants() throws Exception {
  var spec = ModConfig.MACHINES_SERVER_SPEC;
  var original = ConfigTracker.INSTANCE.configSets().get(net.minecraftforge.fml.config.ModConfig.Type.SERVER)
          .stream().filter(config -> ModConfig.MACHINES_SERVER_FILE_NAME.equals(config.getFileName()))
          .findFirst().orElseThrow(() -> new IllegalStateException("Missing " + ModConfig.MACHINES_SERVER_FILE_NAME))
          .getConfigData();
  check(original != null, "No machines server configuration loaded");
  boolean multi = ModConfig.SERVER.mekCentrifugeMultiFluidTank.get();
  var temporary = CommentedConfig.inMemory();
  spec.correct(temporary);
  try {
   spec.setConfig(temporary);
   if (ModList.get().isLoaded("ae2")) PatternPortSmoke.verify(smokeLevel, checks);
   FactoryFluidPortSmoke.verifyBasic();
   checks.add("basic centrifuge retires exact duplicates and holds conflicting native and legacy data through repacking");
   FactoryFluidPortSmoke.verifyCrafting(smokeLevel);
   checks.add("registered upgrade recipe preserves sparse tanks and local receipts, rejects conflicting layouts without consuming inputs");
   MachineUpgradePortSmoke.run(smokeLevel);
   MachinePbUpgradeParitySmoke.verify(smokeLevel, checks);
   MachineUpgradeParitySmoke.verify(smokeLevel, checks);
  } finally {
   spec.setConfig(original);
  }
  check(ModConfig.SERVER.mekCentrifugeMultiFluidTank.get() == multi, "Tank mode leaked into the live config");
 }

 private void onServerTick(TickEvent.ServerTickEvent event) {
  if (event.phase != TickEvent.Phase.END || smokeServer == null || event.getServer() != smokeServer) return;
  try {
   if (awaitingRecipeIndex) {
    if (!CentrifugeRecipeIndex.isCurrent(smokeServer.getRecipeManager()) || RecipeReloadRetryManager.hasPendingRetry()) {
     recipeIndexWaitTicks++;
     if (recipeIndexWaitTicks >= MAX_RECIPE_INDEX_WAIT_TICKS) {
      throw new AssertionError("Centrifuge index or deferred Myriad recipes still pending after "
              + MAX_RECIPE_INDEX_WAIT_TICKS + " server ticks");
     }
     return;
    }
    if (!designer.advance(smokeServer, checks)) return;
    awaitingRecipeIndex = false;
    report.addProperty("recipeIndexReadyAfterTicks", recipeIndexWaitTicks);
    checks.add("centrifuge recipe index published for the server RecipeManager before runtime machine checks");
    ExamplePackPortSmoke.verify(smokeLevel, checks);
    if (Boolean.getBoolean("genesis.smoke.scripts")) ScriptExamplePortSmoke.verify(smokeLevel, checks);
    if (ModList.get().isLoaded("ae2")) UselessPortSmoke.verifyResourceBridges(smokeLevel, checks);
    AcquisitionPortSmoke.verify(smokeLevel, checks);
    MyriadPortSmoke.verify(smokeLevel);
    checks.add("Myriad cache publication and exact aggregated comb and block totals with missing templates");
    PbIdentityPortSmoke.verify(smokeLevel, checks);
    ApiaryProductionPortSmoke.verify(smokeLevel);
    checks.add("mixed-cage gene treats, live apiary upgrade callbacks and reload of paid output under backpressure");
    if (ModList.get().isLoaded("ae2")) {
     Ae2CandidatePortSmoke.verify(smokeLevel);
     checks.add("AE2 exact NBT variants, ambiguous legacy fingerprints, stock retry and resolved whitelist without rescans");
     checks.add("AE2 partial returns, unresolved delivery and retired ME storage after capability changes and replacement");
    }
    verifyMachineVariants();
    checks.add("same-tag sparse tanks merge once and partial local receipts settle against the original physical tank");
    checks.add("byte and int inventory indices accepted, malformed and duplicate slots rejected without mutation");
    checks.add("tier installers, pickaxe drops, workbench, placed cargo and tagged fluids");
    if (ModList.get().isLoaded("ae2")) checks.add("wireless crafting grid retains the recipe after reopening");
    prepareRuntimeChecks(smokeServer, smokeLevel);
    return;
   }

   if (awaitingRuntimeChecks) {
    functionalTicks++;
    if (poweredGrid != null && poweredGrid.getAsBoolean()) poweredGrid = null;
    if (jdteBioFactory != null && jdteBioFactory.getAsBoolean()) {
     report.addProperty("jdteBioFactoryTicks", functionalTicks);
     jdteBioFactory = null;
    }
    if (jdteAcceleration != null && jdteAcceleration.getAsBoolean()) {
     report.addProperty("jdteAccelerationTicks", functionalTicks);
     jdteAcceleration = null;
    }
    if (!report.has("myriadRuntimeTicks") && myriad.verifyReady()) {
     report.addProperty("myriadRuntimeTicks", functionalTicks);
     checks.add("PB and Mek centrifuges each processed a real Myriad comb, producing a random comb and 100 mB honey");
    }
    if (functionalTicks == 12) {
     ApiaryProductionPortSmoke.verifyDeferred(smokeLevel);
     checks.add("quarantined honey only blocks honey production, while item-only paid cycles still settle");
    }
    // A full basic apiary battery may run out before the PB 12 occupation time elapses.
    if (functionalTicks % 100 == 0 && !report.has("apiaryRuntimePassed")) receiveEnergy(smokeApiary);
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
    if (resourceCentrifuge.inputSlot(0).getStack().isEmpty()) {
     verifyResourceOutput(resourceCentrifuge);
     if (!report.has("resourceRuntimeTicks")) {
      report.addProperty("resourceRuntimeTicks", functionalTicks);
      checks.add("resource centrifuge consumed one diamond comb and credited exactly 32 FE without PB output");
     }
    }
    if (report.has("apiaryRuntimePassed") && report.has("centrifugeRuntimePassed") && report.has("resourceRuntimeTicks")
            && report.has("myriadRuntimeTicks") && poweredGrid == null
            && jdteBioFactory == null && jdteAcceleration == null) {
     check(myriad.verifyReady(), "Myriad outputs changed after the first verified cycle");
     if (ModList.get().isLoaded("industrialforegoingsouls")) {
      SoulPortSmoke.verify(smokeLevel, checks);
      check(smokeLevel.setChunkForced(0, 0, false), "Failed to release soul test chunk");
     }
     smokeServer.saveEverything(true, true, true);
     ChunkPos testChunk = new ChunkPos(smokeOrigin);
     check(smokeLevel.setChunkForced(testChunk.x, testChunk.z, false), "Failed to release runtime chunk");
     awaitingRuntimeChecks = false;
     awaitingChunkUnload = true;
     return;
    }
    if (functionalTicks >= MAX_FUNCTIONAL_TICKS) {
     throw new AssertionError("Timed out waiting for real apiary and centrifuge output after "
             + MAX_FUNCTIONAL_TICKS + " server ticks. Current apiary bee state="
             + smokeApiary.getBeeSlot(0).getState() + ", centrifuge fluid="
             + smokeCentrifuge.fluidOutputTank().getFluidAmount() + ", " + myriad.state());
    }
    return;
   }

   if (awaitingChunkUnload) {
    unloadTicks++;
    if (sawChunkUnload && !smokeLevel.hasChunkAt(smokeOrigin)) {
     check(ResourceOutputAccess.find(resourceCentrifuge) == null, "Unloaded resource machine still has output access");
     report.addProperty("chunkUnloadTicks", unloadTicks);
     verifySavedMachines();
     checks.add("apiary bee/output and centrifuge fluid survive world chunk save, unload and reload");
     awaitingChunkUnload = false;
     finish(smokeServer);
     return;
    }
    if (unloadTicks >= MAX_CHUNK_UNLOAD_TICKS) {
     report.addProperty("chunkState", smokeLevel.getChunkSource().getChunkDebugData(new ChunkPos(smokeOrigin)));
     report.addProperty("unloadEvent", sawChunkUnload);
     smokeLevel.saveDebugReport(Files.createDirectories(Path.of("unload-debug")));
     throw new AssertionError("Runtime test chunk remained loaded after save for "
             + MAX_CHUNK_UNLOAD_TICKS + " server ticks, so disk-backed reload could not be verified");
    }
   }
  } catch (Throwable error) {
   fail(smokeServer, error);
  }
 }

 private void verifySavedMachines() {
  if (Boolean.getBoolean("genesis.smoke.poweredGrid")) {
   PoweredGridPortSmoke.verifySaved(smokeLevel, smokeOrigin.offset(6, 3, 6), checks);
  }
  smokeLevel.getChunkAt(smokeOrigin);
  var hive = smokeLevel.getBlockEntity(smokeOrigin);
  var centrifuge = smokeLevel.getBlockEntity(smokeOrigin.offset(2, 0, 0));
  var resource = smokeLevel.getBlockEntity(smokeOrigin.offset(4, 0, 0));
  check(hive != smokeApiary && centrifuge != smokeCentrifuge && resource != resourceCentrifuge,
          "Reload reused a previous machine instance");
  check(hive instanceof TileEntityMekApiary apiary && apiary.getBeeSlot(0).getBeeData() != null
          && hasIronCombOutput(apiary), "Saved apiary lost its bee or produced comb");
  check(centrifuge instanceof TileEntityMekCentrifuge iron && iron.inputSlot(0).isEmpty()
          && iron.fluidOutputTank().getFluidAmount() == 50
          && iron.fluidOutputTank().getFluid().getFluid() == cy.jdkdigital.productivebees.init.ModFluids.HONEY.get(),
          "Saved iron comb did not yield exactly 50 mB of honey");
  check(resource instanceof TileEntityMekCentrifuge, "Saved resource centrifuge is missing");
  verifyResourceOutput((TileEntityMekCentrifuge) resource);
 }

 private static void verifyResourceOutput(TileEntityMekCentrifuge machine) {
  check(machine != null, "Resource centrifuge did not survive disk reload");
  var state = ResourceHiveHost.existing(machine);
  check(state != null, "Resource centrifuge lost its host binding");
  var balances = state.account(machine).available();
  check(balances.equals(Map.of(ResourceTypes.FE, 32L)), "Unexpected diamond comb credit: " + balances);
  check(machine.inputSlot(0).getStack().isEmpty(), "Diamond comb remained after credit");
  check(machine.fluidOutputTank().isEmpty() && machine.primaryOutputSlot(0).isEmpty()
          && machine.secondaryOutputSlot(0).isEmpty() && machine.tertiaryOutputSlot(0).isEmpty(),
          "Diamond comb produced PB items or fluid despite include_pb_outputs=false");
 }

 static int receiveEnergy(TileEntityMekanism machine) {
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
