package com.ayoshiko.portSmoke;

import com.ayoshiko.productivebeesgenesis.api.resource.ResourceHostApi;
import com.ayoshiko.productivebeesgenesis.resource.ResourceAccount;
import com.ayoshiko.productivebeesgenesis.resource.ResourceRuntime;
import com.ayoshiko.productivebeesgenesis.resource.ResourceTypes;
import com.ayoshiko.productivebeesgenesis.util.PbDataComponents;
import com.direwolf20.justdirethings.setup.Registration;
import com.direwolf20.justdirethings.util.MiscHelpers.RedstoneMode;
import com.google.gson.JsonArray;
import com.jdte.common.blockentities.BioFactoryBE;
import com.jdte.common.recipes.BioFactoryRecipe;
import com.jdte.common.upgrades.BioFactoryUpgradeItemStackHandler;
import com.jdte.setup.JDTEBlockEntities;
import com.jdte.setup.JDTEBlocks;
import com.jdte.setup.JDTEFluids;
import com.mojang.authlib.GameProfile;
import cy.jdkdigital.productivebees.common.item.BeeCage;
import cy.jdkdigital.productivebees.init.ModEntities;
import cy.jdkdigital.productivebees.init.ModItems;
import cy.jdkdigital.productivebees.util.BeeAttributes;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.ItemTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.capability.IFluidHandler;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import static com.ayoshiko.portSmoke.MachineUpgradePortSmoke.check;

/** JDTE 0.6.5.4 defaults. Only the registered server ticker advances the machine. */
final class JdteBioFactorySmoke implements BooleanSupplier {
    private static final ResourceLocation DIAMOND = ResourceLocation.parse("productivebees:diamond");
    private static final TagKey<Item> POLLEN = ItemTags.create(ResourceLocation.parse("forge:pollen"));
    private static final int COST = 1000;
    private static final int WORK = 600;
    // The external bee costs are 10 x 10 mB time and 100 x 5 mB life. Leave insufficient
    // remainders to test the following unboosted cycle, including their NBT identities.
    private static final int TIME = 100;
    private static final int LIFE = 500;
    private static final int WATER = 777;
    private static final int TIME_LEFT = 17;
    private static final int LIFE_LEFT = 23;
    private static final int UPGRADED_ROLLS = 8;
    private static final int UPGRADED_BALANCE = 192 + UPGRADED_ROLLS * 64;
    private enum Phase { UNBOUND, UNPOWERED, SHORT, BLOCKED, BOOSTED, NORMAL, FINAL_SETTLEMENT, UPGRADED, NATIVE }

    private final ServerLevel level;
    private final BlockPos pos;
    private final JsonArray checks;
    private final ItemStack cage;
    private ResourceAccount.Reference source;
    private final UUID owner = new UUID(0, 0x654L);
    private BioFactoryBE factory;
    private Phase phase = Phase.UNBOUND;
    private ItemStack[] originalOutputs;
    private int ticks;
    private int held;

    static BooleanSupplier start(ServerLevel level, BlockPos pos, JsonArray checks) {
        return new JdteBioFactorySmoke(level, pos.immutable(), checks);
    }

    private JdteBioFactorySmoke(ServerLevel level, BlockPos pos, JsonArray checks) {
        this.level = level;
        this.pos = pos;
        this.checks = checks;
        var spec = ResourceRuntime.pbCatalog(level).get(DIAMOND);
        check(spec != null && spec.validForJdte() && spec.mixed() && spec.outputs().size() == 1
                && spec.outputs().get(0).key().equals(ResourceTypes.FE) && spec.outputs().get(0).amount() == 64,
                "JDTE requires the mixed PB12 diamond bee and 64 FE fixture: " + spec);
        check(level.isEmptyBlock(pos) && level.setBlockAndUpdate(pos, JDTEBlocks.BIO_FACTORY.get().defaultBlockState()),
                "Could not place JDTE bio factory at " + pos);
        factory = (BioFactoryBE) level.getBlockEntity(pos);
        check(factory != null && factory.getType() == JDTEBlockEntities.BIO_FACTORY.get()
                && factory.getStandardEnergyCost() == COST && factory.getMachineData().get(1) == WORK,
                "Wrong JDTE factory registration or non-default cycle settings");
        factory.setPlacedBy(owner);
        factory.setMultiplier(2);
        check(ResourceHostApi.adapter(factory) != null && ResourceHostApi.adapter(factory).ready(factory),
                "No active Genesis host adapter for the registered JDTE bio factory");
        var bee = ModEntities.CONFIGURABLE_BEE.get().create(level);
        check(bee != null, "Cannot create PB12 diamond bee");
        bee.setBeeType(DIAMOND.toString());
        bee.setDefaultAttributes();
        bee.setAttributeValue(BeeAttributes.PRODUCTIVITY, 0);
        bee.setAttributeValue(BeeAttributes.BEHAVIOR, 2);
        bee.setAttributeValue(BeeAttributes.WEATHER_TOLERANCE, 2);
        cage = new ItemStack(ModItems.BEE_CAGE.get());
        BeeCage.captureEntity(bee, cage);
        var input = factory.getAutomationItemHandler();
        check(BeeCage.isFilled(cage) && input.insertItem(0, cage.copy(), false).isEmpty()
                && input.insertItem(1, new ItemStack(Items.DIAMOND_BLOCK), false).isEmpty(),
                "JDTE rejected the diamond bee cage or its diamond block flower");
        check(ResourceHostApi.adapter(factory).hasLiveWork(factory), "Inserted JDTE bee did not protect the binding");
        var fluids = factory.getInputFluidHandler();
        for (var stack : new FluidStack[]{new FluidStack(JDTEFluids.LIFE_FLUID_SOURCE.get(), LIFE + LIFE_LEFT),
                new FluidStack(Registration.TIME_FLUID_SOURCE.get(), TIME + TIME_LEFT), new FluidStack(Fluids.WATER, WATER)}) {
            check(fluids.fill(stack, IFluidHandler.FluidAction.EXECUTE) == stack.getAmount(), "JDTE rejected " + stack);
        }
        supply(COST + 3);
        verify(0, 0, COST + 3, false);
    }

    @Override public boolean getAsBoolean() {
        int progress = factory.getMachineData().get(0);
        check(++ticks <= 1200, "JDTE bio factory timeout in " + phase + ", progress=" + progress
                + ", energy=" + factory.getEnergyStored() + ", account=" + ResourceHostApi.status(factory));
        switch (phase) {
            case UNBOUND -> {
                verify(0, 0, COST + 3, false);
                if (progress < WORK || ++held < 5) return false;
                var visitor = new FakePlayer(level, new GameProfile(new UUID(0, 0x655L), "[PBG_Visitor]"));
                visitor.moveTo(pos.getX() + 1.5, pos.getY(), pos.getZ() + 0.5);
                check(!visitor.hasPermissions(2) && visitor.mayBuild() && level.mayInteract(visitor, pos)
                                && !ResourceHostApi.adapter(factory).canAccess(visitor, factory),
                        "JDTE owner check was not the reason for denying the visitor");
                try {
                    ResourceHostApi.bind(visitor, factory);
                    throw new AssertionError("JDTE allowed a visitor to bind another player's factory");
                } catch (SecurityException expected) {
                    verify(0, 0, COST + 3, false);
                }
                check(factory.extractEnergy(COST + 3, false) == COST + 3, "Could not withdraw the unbound factory's FE");
                var player = new FakePlayer(level, new GameProfile(owner, "[PBG_JDTE]"));
                player.moveTo(pos.getX() + 1.5, pos.getY(), pos.getZ() + 0.5);
                source = ResourceHostApi.bind(player, factory);
                check(source != null, "Could not bind JDTE factory after waiting for an account");
                try {
                    ResourceHostApi.detach(player, factory);
                    throw new AssertionError("JDTE allowed a live bee and completed work to detach");
                } catch (IllegalStateException expected) {
                    check("Resource host still has live work".equals(expected.getMessage()), "Unexpected detach refusal: " + expected);
                }
                verify(0, 0, 0, false);
                checks.add("JDTE unbound diamond bee made no output despite sufficient FE, rejected a visitor binding and prevented live work detachment");
                advance(Phase.UNPOWERED);
            }
            case UNPOWERED -> {
                verify(0, 0, 0, false);
                if (progress < WORK || ++held < 5) return false;
                reload();
                verify(0, 0, 0, false);
                supply(COST - 1);
                advance(Phase.SHORT);
            }
            case SHORT -> {
                verify(0, 0, COST - 1, false);
                check(progress == WORK, "Insufficient power lost completed JDTE work");
                if (++held < 5) return false;
                check(factory.getActiveOutputSlots() == BioFactoryBE.BASE_OUTPUT_SLOTS, "Wrong JDTE output slot count");
                for (int i = 0; i < factory.getActiveOutputSlots(); i++) {
                    factory.getMachineHandler().setStackInSlot(BioFactoryBE.OUTPUT_START_SLOT + i, new ItemStack(Items.STONE, 64));
                }
                supply(4);
                advance(Phase.BLOCKED);
            }
            case BLOCKED -> {
                verify(0, 0, COST + 3, true);
                check(progress == WORK, "Full output lost completed JDTE work");
                if (++held < 5) return false;
                for (int i = 0; i < factory.getActiveOutputSlots(); i++) {
                    var removed = factory.getMachineHandler().extractItem(BioFactoryBE.OUTPUT_START_SLOT + i, 64, false);
                    check(removed.is(Items.STONE) && removed.getCount() == 64, "JDTE changed blocked output " + i);
                }
                checks.add("JDTE bio factory retained completed work across NBT and made no debit or credit at 0 FE, 999 FE or full outputs");
                factory.setRedstoneSettings(RedstoneMode.PULSE.ordinal());
                check(level.isEmptyBlock(pos.above()) && level.setBlockAndUpdate(pos.above(), Blocks.REDSTONE_BLOCK.defaultBlockState()),
                        "Unable to pulse JDTE factory");
                factory.evaluateRedstone();
                check(factory.getRedstoneControlData().pulsed, "JDTE did not detect a rising redstone edge");
                advance(Phase.BOOSTED);
            }
            case BOOSTED -> {
                check(progress == 0 && !factory.getRedstoneControlData().pulsed,
                        "JDTE did not settle its completed work on the first pulse");
                verify(2, 128, 3, false);
                check(level.removeBlock(pos.above(), false), "Could not end JDTE redstone pulse");
                factory.setRedstoneSettings(RedstoneMode.IGNORED.ordinal());
                reload();
                verify(2, 128, 3, false);
                checks.add("JDTE boosted diamond bee paid 1000 FE, 100 mB time and 500 mB life for two typed combs and 128 account FE on one redstone pulse");
                advance(Phase.NORMAL);
            }
            case NORMAL -> {
                verify(2, 128, 3, false);
                if (progress < WORK || ++held < 5) return false;
                supply(COST);
                advance(Phase.FINAL_SETTLEMENT);
            }
            case FINAL_SETTLEMENT -> {
                if (held == 0 && progress == WORK) {
                    verify(2, 128, COST + 3, false);
                    return false;
                }
                verify(3, 192, 3, false);
                if (++held == 1) {
                    check(progress == 0, "JDTE normal cycle did not reset progress");
                    reload();
                    verify(3, 192, 3, false);
                }
                if (held < 25) return false;
                checks.add("JDTE unboosted cycle added one typed comb and 64 FE, preserved fluid remainders and the original account after NBT reload");
                installUpgrades();
                supply(COST);
                advance(Phase.UPGRADED);
            }
            case UPGRADED -> {
                if (factory.getEnergyStored() == COST + 3) {
                    verify(3, 192, COST + 3, false);
                    return false;
                }
                check(progress == 0, "JDTE upgraded cycle did not reset progress");
                verify(3, UPGRADED_BALANCE, 3, false);
                reload();
                verify(3, UPGRADED_BALANCE, 3, false);
                check(factory.getProductivityMultiplier() == UPGRADED_ROLLS,
                        "JDTE productivity upgrades did not survive reload");
                checks.add("JDTE recognized all four PB12 productivity tiers, rejected a fifth upgrade and delivered eight typed comb blocks plus 512 FE");
                prepareNative();
                advance(Phase.NATIVE);
            }
            case NATIVE -> {
                boolean done = factory.getEnergyStored() == 3;
                verifyNative(done);
                if (!done) return false;
                if (++held == 1) {
                    check(progress == 0, "JDTE native cycle did not reset progress");
                    reload();
                    verifyNative(true);
                }
                if (held < 25) return false;
                checks.add("JDTE native recipe paid 100 mB process water, 10 mB time and 1000 FE for two ink sacs, preserving earlier PB items and account");
                return true;
            }
        }
        return false;
    }

    private void installUpgrades() {
        var tiers = List.of(ModItems.UPGRADE_PRODUCTIVITY.get(), ModItems.UPGRADE_PRODUCTIVITY_2.get(),
                ModItems.UPGRADE_PRODUCTIVITY_3.get(), ModItems.UPGRADE_PRODUCTIVITY_4.get());
        var ids = BioFactoryUpgradeItemStackHandler.getProductivityUpgradeIds();
        check(ids.size() == tiers.size() && ids.stream().allMatch(ForgeRegistries.ITEMS::containsKey),
                "JDTE lists missing PB productivity upgrades: " + ids);
        var upgrades = factory.getUpgradeHandler();
        for (int i = 0; i < tiers.size(); i++) {
            var upgrade = new ItemStack(tiers.get(i));
            check(ids.contains(ForgeRegistries.ITEMS.getKey(tiers.get(i)))
                            && BioFactoryUpgradeItemStackHandler.getProductivityTier(upgrade) == i + 1
                            && upgrades.insertItem(0, upgrade, true).isEmpty() && upgrades.getStackInSlot(0).isEmpty(),
                    "JDTE did not recognize or simulated a write for tier " + (i + 1));
        }
        // Two alpha, one gamma and one omega give exactly 1 + 2*1.2 + 2 + 2.6 = 8 rolls.
        int[] selected = {0, 0, 2, 3};
        for (int i = 0; i < selected.length; i++) {
            check(upgrades.insertItem(i, new ItemStack(tiers.get(selected[i])), false).isEmpty(),
                    "JDTE refused a PB12 productivity upgrade in slot " + i);
        }
        var fifth = new ItemStack(tiers.get(1));
        check(ItemStack.matches(fifth, upgrades.insertItem(4, fifth.copy(), false)) && upgrades.getStackInSlot(4).isEmpty()
                        && upgrades.getProductivityCount() == 4 && upgrades.countProductivityTier(4) == 1
                        && factory.getProductivityMultiplier() == UPGRADED_ROLLS,
                "JDTE ignored the productivity cap or multiplier: " + factory.getProductivityMultiplier());
    }

    private void prepareNative() {
        var id = ResourceLocation.parse("genesis_port_smoke:jdte_water_cycle");
        check(level.getRecipeManager().byKey(id).orElseThrow() instanceof BioFactoryRecipe recipe
                        && recipe.processFluidAmount() == 100 && recipe.energy() == COST,
                "JDTE process-fluid fixture did not load through the real recipe serializer");
        var inventory = factory.getMachineHandler();
        originalOutputs = new ItemStack[BioFactoryBE.OUTPUT_SLOTS];
        for (int i = 0; i < originalOutputs.length; i++) {
            originalOutputs[i] = inventory.getStackInSlot(BioFactoryBE.OUTPUT_START_SLOT + i).copy();
        }
        check(ItemStack.matches(cage, inventory.extractItem(BioFactoryBE.SPECIMEN_SLOT, 1, false))
                        && inventory.extractItem(BioFactoryBE.FOOD_SLOT, 1, false).is(Items.DIAMOND_BLOCK),
                "JDTE could not return the original PB specimen and flower");
        var input = factory.getAutomationItemHandler();
        check(input.insertItem(0, new ItemStack(Items.SQUID_SPAWN_EGG), false).isEmpty()
                        && input.insertItem(1, new ItemStack(Items.KELP, 3), false).isEmpty(),
                "JDTE rejected native squid and kelp inputs");
        supply(COST);
        verifyNative(false);
    }

    private void verifyNative(boolean done) {
        var status = ResourceHostApi.status(factory);
        check(source.equals(status.source()) && !status.paused() && status.available().equals(Map.of(ResourceTypes.FE, (long) UPGRADED_BALANCE)),
                "JDTE native recipe changed the PB account: " + status);
        check(factory.getEnergyStored() == (done ? 3 : COST + 3)
                        && factory.getLifeFluidTank().getFluid().isFluidStackIdentical(new FluidStack(JDTEFluids.LIFE_FLUID_SOURCE.get(), LIFE_LEFT))
                        && factory.getTimeFluidTank().getFluid().isFluidStackIdentical(new FluidStack(Registration.TIME_FLUID_SOURCE.get(), TIME_LEFT - (done ? 10 : 0)))
                        && factory.getProcessFluidTank().getFluid().isFluidStackIdentical(new FluidStack(Fluids.WATER, WATER - (done ? 100 : 0)))
                        && factory.getProductFluidTank().isEmpty(), "JDTE native energy or fluid debit mismatch");
        var inventory = factory.getMachineHandler();
        check(ItemStack.matches(inventory.getStackInSlot(BioFactoryBE.SPECIMEN_SLOT), new ItemStack(Items.SQUID_SPAWN_EGG))
                        && ItemStack.matches(inventory.getStackInSlot(BioFactoryBE.FOOD_SLOT), new ItemStack(Items.KELP, done ? 1 : 3)),
                "JDTE native recipe consumed the wrong inputs");
        int ink = 0;
        for (int i = 0; i < originalOutputs.length; i++) {
            var output = inventory.getStackInSlot(BioFactoryBE.OUTPUT_START_SLOT + i);
            if (originalOutputs[i].isEmpty() && output.is(Items.INK_SAC) && i < factory.getActiveOutputSlots()) {
                ink += output.getCount();
            } else {
                check(ItemStack.matches(originalOutputs[i], output), "JDTE native recipe changed PB output " + i);
            }
        }
        check(ink == (done ? 2 : 0), "Unexpected native JDTE ink output: " + ink);
    }

    private void advance(Phase next) {
        phase = next;
        held = 0;
    }

    private void supply(int amount) {
        var energy = factory.getCapability(ForgeCapabilities.ENERGY, Direction.NORTH)
                .orElseThrow(() -> new AssertionError("Missing JDTE energy input"));
        check(energy.receiveEnergy(amount, false) == amount, "JDTE did not accept " + amount + " FE");
    }

    private void reload() {
        var old = factory;
        var before = old.saveWithFullMetadata();
        var replacement = BlockEntity.loadStatic(pos, level.getBlockState(pos), before.copy());
        check(replacement instanceof BioFactoryBE, "JDTE block entity could not load its own NBT");
        // Replacing the same live binding preserves it. Explicitly breaking the block would retire it.
        level.setBlockEntity(replacement);
        factory = (BioFactoryBE) replacement;
        check(old.isRemoved() && level.getBlockEntity(pos) == replacement
                && factory.getMachineData().get(0) == before.getInt("progress") && factory.getMultiplier() == 2
                && owner.equals(factory.placedByUUID)
                && before.getCompound("inventory").equals(factory.saveWithFullMetadata().getCompound("inventory"))
                && before.getCompound("upgrades").equals(factory.saveWithFullMetadata().getCompound("upgrades")),
                "JDTE NBT lost progress, owner, multiplier or inventory in " + phase);
    }

    private void verify(int combs, long balance, int energy, boolean blocked) {
        var status = ResourceHostApi.status(factory);
        if (source == null) {
            check(status.source() == null && status.paused() && status.available().isEmpty() && status.detail().equals("unbound"),
                    "JDTE unexpectedly bound or credited itself: " + status);
        } else {
            check(source.equals(status.source()) && !status.paused()
                    && status.available().equals(balance == 0 ? Map.of() : Map.of(ResourceTypes.FE, balance)),
                    "JDTE account mismatch in " + phase + ": " + status);
        }
        check(factory.getEnergyStored() == energy, "JDTE energy in " + phase + ": " + factory.getEnergyStored());
        var fluids = factory.getCombinedFluidHandler();
        check(fluids.getFluidInTank(0).isFluidStackIdentical(new FluidStack(JDTEFluids.LIFE_FLUID_SOURCE.get(),
                        LIFE_LEFT + (balance == 0 ? LIFE : 0)))
                && fluids.getFluidInTank(1).isFluidStackIdentical(new FluidStack(Registration.TIME_FLUID_SOURCE.get(),
                        TIME_LEFT + (balance == 0 ? TIME : 0)))
                && fluids.getFluidInTank(2).isFluidStackIdentical(new FluidStack(Fluids.WATER, WATER))
                && fluids.getFluidInTank(3).isEmpty(), "JDTE fluid mismatch in " + phase);
        var inventory = factory.getMachineHandler();
        check(ItemStack.matches(cage, inventory.getStackInSlot(BioFactoryBE.SPECIMEN_SLOT))
                && ItemStack.matches(new ItemStack(Items.DIAMOND_BLOCK), inventory.getStackInSlot(BioFactoryBE.FOOD_SLOT))
                && inventory.getStackInSlot(BioFactoryBE.SECONDARY_INPUT_SLOT).isEmpty()
                && inventory.getStackInSlot(BioFactoryBE.TERTIARY_INPUT_SLOT).isEmpty(),
                "JDTE changed the reusable bee specimen or flower in " + phase);
        int actual = 0;
        int blocks = 0;
        int pollen = 0;
        for (int i = 0; i < BioFactoryBE.OUTPUT_SLOTS; i++) {
            var stack = inventory.getStackInSlot(BioFactoryBE.OUTPUT_START_SLOT + i);
            if (blocked && i < factory.getActiveOutputSlots()) {
                check(stack.is(Items.STONE) && stack.getCount() == 64, "JDTE overwrote blocked slot " + i);
            } else if (!stack.isEmpty()) {
                check(i < factory.getActiveOutputSlots() && combs > 0, "Unexpected JDTE output slot " + i);
                if (stack.is(ModItems.CONFIGURABLE_HONEYCOMB.get())) {
                    check(DIAMOND.equals(PbDataComponents.getBeeType(stack)), "JDTE produced the wrong NBT comb");
                    actual += stack.getCount();
                } else if (stack.is(ModItems.CONFIGURABLE_COMB_BLOCK.get())) {
                    check(DIAMOND.equals(PbDataComponents.getBeeType(stack)), "JDTE produced the wrong NBT comb block");
                    blocks += stack.getCount();
                } else {
                    check(stack.is(POLLEN), "Unexpected JDTE output: " + stack);
                    pollen += stack.getCount();
                }
            }
        }
        check(actual == combs, "Expected " + combs + " JDTE diamond combs in " + phase + ", got " + actual);
        check(blocks == (balance == UPGRADED_BALANCE ? UPGRADED_ROLLS : 0), "Unexpected JDTE comb blocks in " + phase + ": " + blocks);
        check(pollen <= combs + blocks, "JDTE produced more than one pollen per roll in " + phase);
    }
}
