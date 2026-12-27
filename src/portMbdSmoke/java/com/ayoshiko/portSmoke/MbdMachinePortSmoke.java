package com.ayoshiko.portSmoke;

import com.ayoshiko.productivebeesgenesis.authoring.BeeDesignerEggs;
import com.ayoshiko.productivebeesgenesis.authoring.BeeDesignerMachineRecipes;
import com.ayoshiko.productivebeesgenesis.authoring.BeeDesignerMachineRuntime;
import com.ayoshiko.productivebeesgenesis.port.ForgeChemicalIngredient;
import com.ayoshiko.productivebeesgenesis.port.ForgeChemicals;
import com.ayoshiko.productivebeesgenesis.port.ForgeRecipeCodecs;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.lowdragmc.mbd2.api.blockentity.IMachineBlockEntity;
import com.lowdragmc.mbd2.api.capability.recipe.IO;
import com.lowdragmc.mbd2.api.recipe.MBDRecipe;
import com.lowdragmc.mbd2.api.recipe.MBDRecipeSerializer;
import com.lowdragmc.mbd2.api.recipe.MBDRecipeType;
import com.lowdragmc.mbd2.common.event.MBDRegistryEvent;
import com.lowdragmc.mbd2.common.machine.MBDMachine;
import com.lowdragmc.mbd2.common.machine.definition.MBDMachineDefinition;
import com.lowdragmc.mbd2.common.machine.definition.config.ConfigMachineSettings;
import com.lowdragmc.mbd2.common.machine.definition.config.ConfigRecipeLogicSettings;
import com.lowdragmc.mbd2.common.trait.item.ItemSlotCapabilityTrait;
import com.lowdragmc.mbd2.common.trait.item.ItemSlotCapabilityTraitDefinition;
import io.netty.buffer.Unpooled;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.function.BooleanSupplier;
import java.util.List;

import static com.ayoshiko.portSmoke.DesignerPublicationPortSmoke.MACHINE;
import static com.ayoshiko.portSmoke.DesignerPublicationPortSmoke.MACHINE_TYPE;

/** Optional, test-only MBD2 host. The designer supplies its recipe through the actual published data pack. */
@Mod.EventBusSubscriber(modid = "genesis_port_smoke", bus = Mod.EventBusSubscriber.Bus.MOD)
public final class MbdMachinePortSmoke implements BooleanSupplier {
    private static final BlockPos POSITION = new BlockPos(53, 114, 53);
    private static final ChunkPos CHUNK = new ChunkPos(POSITION);
    private static final String INPUT = "honey_input";
    private static final String OUTPUT = "egg_output";
    private final MBDMachine machine;
    private final ServerLevel level;
    private final MBDRecipe recipe;
    private final JsonArray checks;
    private final ResourceLocation bee;
    private final ItemSlotCapabilityTrait input;
    private final ItemSlotCapabilityTrait output;
    private int ticks;
    private int firstOutput;
    private boolean working;

    @SubscribeEvent
    public static void registerType(MBDRegistryEvent.MBDRecipeType event) {
        event.register(new MBDRecipeType(MACHINE_TYPE));
    }

    @SubscribeEvent
    public static void registerMachine(MBDRegistryEvent.Machine event) {
        var settings = ConfigRecipeLogicSettings.builder().enable(true).recipeType(MACHINE_TYPE).alwaysSearchRecipe(true).build();
        event.register(MBDMachineDefinition.builder().id(MACHINE_TYPE).recipeLogicSettings(settings)
                .machineSettings(() -> ConfigMachineSettings.builder().hasUI(false)
                        .traitDefinition(slot(INPUT, IO.IN)).traitDefinition(slot(OUTPUT, IO.OUT)).build()).build());
    }

    private static ItemSlotCapabilityTraitDefinition slot(String name, IO io) {
        var slot = new ItemSlotCapabilityTraitDefinition();
        slot.setName(name);
        slot.setSlotSize(1);
        slot.setRecipeHandlerIO(io);
        return slot;
    }

    public MbdMachinePortSmoke(MinecraftServer server, JsonArray checks, ResourceLocation bee) {
        this.checks = checks;
        this.bee = bee;
        var descriptor = BeeDesignerMachineRuntime.catalog().stream()
                .filter(entry -> entry.get("id").getAsString().equals(MACHINE_TYPE.toString())).findFirst().orElseThrow();
        check(descriptor.get("item_input").getAsBoolean() && descriptor.get("item_output").getAsBoolean()
                && descriptor.get("host").getAsString().equals("MBD2") && descriptor.get("version").getAsString().equals("1.0.40"),
                "MBD2 machine missing from designer catalog: " + descriptor);
        verifyCapabilityCodecs(server);
        var manager = server.getRecipeManager();
        var active = manager.byKey(MACHINE).orElseThrow();
        check(active instanceof MBDRecipe recipe && recipe.id.equals(MACHINE) && recipe.duration == 20
                && MACHINE_TYPE.equals(recipe.recipeType.getRegistryName()), "Unexpected MBD2 recipe: " + active);
        var content = ForgeRecipeCodecs.source(manager, active).getAsJsonObject("outputs").getAsJsonArray("item")
                .get(0).getAsJsonObject().getAsJsonObject("content");
        check(content.get("type").getAsString().equals("mbd2:sized") && content.get("count").getAsInt() == 2
                && content.getAsJsonObject("ingredient").get("type").getAsString().equals("forge:nbt"),
                "Machine output lost its native size or Forge NBT ingredient: " + content);
        recipe = (MBDRecipe) active;
        level = server.overworld();
        check(level.setChunkForced(CHUNK.x, CHUNK.z, true), "MBD2 fixture chunk is already forced");
        level.getChunkAt(POSITION);
        var block = BuiltInRegistries.BLOCK.get(MACHINE_TYPE);
        check(level.isEmptyBlock(POSITION) && level.setBlockAndUpdate(POSITION, block.defaultBlockState()), "Could not place MBD2 press");
        machine = (MBDMachine) ((IMachineBlockEntity) level.getBlockEntity(POSITION)).getMetaMachine();
        input = machine.getTraitByName(ItemSlotCapabilityTrait.class, INPUT);
        output = machine.getTraitByName(ItemSlotCapabilityTrait.class, OUTPUT);
        check(machine.getRecipeType() == active.getType() && input.storage.getStackInSlot(0).isEmpty()
                && output.storage.getStackInSlot(0).isEmpty() && input.storage.insertItem(0, new ItemStack(Items.HONEY_BOTTLE), false, true).isEmpty(),
                "MBD2 press did not accept the expected input");
        checks.add("MBD2 1.0.40 registered a real egg press, and its published recipe and native NBT survived both designer reloads");
    }

    // Separate from the item-only press. Use the game's registered serializers, including the real four Mekanism registries.
    private void verifyCapabilityCodecs(MinecraftServer server) {
        var type = MACHINE_TYPE.toString();
        var portable = BeeDesignerMachineRecipes.create(BeeDesignerMachineRecipes.Host.MBD2, type, type, bee.toString());
        BeeDesignerMachineRecipes.recipeIdentity(portable, "genesis_port_smoke:designer/capabilities");
        for (boolean input : List.of(true, false)) {
            JsonObject fluid = new JsonObject();
            fluid.addProperty("fluid", input ? "minecraft:water" : "minecraft:lava");
            fluid.addProperty("amount", input ? 773 : 219);
            BeeDesignerMachineRecipes.append(portable, "fluid", input, fluid);
            JsonObject energy = new JsonObject();
            energy.addProperty("amount", input ? 1536 : 23);
            BeeDesignerMachineRecipes.append(portable, "energy", input, energy);
            for (int family : List.of(2, 0, 3, 1)) {
                var registry = ForgeChemicals.registries().get(family);
                var chemical = registry.getValues().stream().filter(value -> !value.isEmptyType())
                        .min(java.util.Comparator.comparing(value -> value.getRegistryName().toString())).orElseThrow();
                var stack = ForgeChemicalIngredient.of(chemical, (input ? 4_000_000_000L : 25L) + family);
                BeeDesignerMachineRecipes.append(portable, "chemical", input, stack.definition());
            }
        }
        BeeDesignerMachineRuntime.validate(portable, server);
        var decoded = (MBDRecipe) ForgeRecipeCodecs.decode(portable);
        var serializer = MBDRecipeSerializer.SERIALIZER;
        var encoded = serializer.toJson(decoded);
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            serializer.toNetwork(buffer, decoded);
            var synced = serializer.fromNetwork(decoded.id, buffer);
            check(decoded.inputs.size() == 7 && decoded.outputs.size() == 7 && buffer.readableBytes() == 0
                            && synced != null && synced.id.equals(decoded.id) && encoded.equals(serializer.toJson(synced)),
                    "MBD2 network round trip changed a capability: " + encoded + " -> "
                            + (synced == null ? "null" : serializer.toJson(synced)));
        } finally {
            buffer.release();
        }
        checks.add("MBD2 JSON and network codecs retain items, fluids, FE and all four Mekanism chemical families at 64-bit amounts");
    }

    @Override
    public boolean getAsBoolean() {
        var logic = machine.getRecipeLogic();
        ++ticks;
        if (ticks == 10 && !working && !logic.isWorking()) {
            var match = recipe.matchRecipe(machine);
            check(level.shouldTickBlocksAt(POSITION) && machine.runRecipeLogic() && match.isSuccess()
                            && machine.getRecipeType().searchRecipe(level.getRecipeManager(), machine).contains(recipe),
                    "MBD2 press did not see its recipe. Ticking=" + level.shouldTickBlocksAt(POSITION)
                            + ", enabled=" + machine.runRecipeLogic() + ", input=" + input.storage.getStackInSlot(0)
                            + ", handlers=" + machine.getRecipeCapabilitiesProxy() + ", match=" + match
                            + (match.reason() == null ? "" : " " + match.reason().get().getString()));
        }
        check(ticks <= 200, "MBD2 press timeout: " + logic.getStatus() + " at " + logic.getProgress() + "/" + logic.getDuration());
        if (logic.isWorking()) {
            check(logic.getLastRecipe() != null && logic.getLastRecipe().id.equals(MACHINE) && logic.getDuration() == 20,
                    "MBD2 press started the wrong recipe or duration");
            working = true;
        }
        ItemStack stack = output.storage.getStackInSlot(0);
        if (stack.isEmpty() && firstOutput == 0) return false;
        if (firstOutput == 0) firstOutput = ticks;
        check(working && ticks >= 20 && input.storage.getStackInSlot(0).isEmpty() && stack.getCount() == 2
                && bee.equals(BeeDesignerEggs.bee(stack)) && ItemStack.isSameItemSameTags(stack, BeeDesignerEggs.egg(bee.toString())),
                "MBD2 press changed the output, duplicated it or lost its bee type: " + stack + " " + stack.getTag());
        if (ticks - firstOutput < 25) return false;
        check(level.setChunkForced(CHUNK.x, CHUNK.z, false), "Could not release MBD2 fixture chunk");
        checks.add("MBD2 server ticks consumed one honey bottle, produced precisely two typed designer spawn eggs and stayed idle");
        return true;
    }

    private static void check(boolean value, String detail) {
        if (!value) throw new AssertionError(detail);
    }
}
