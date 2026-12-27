package com.ayoshiko.productivebeesgenesis.logistics;

import com.ayoshiko.productivebeesgenesis.ProductiveBeesGenesis;
import com.ayoshiko.productivebeesgenesis.apiary.ApiaryOutputDiagnostics;
import com.ayoshiko.productivebeesgenesis.apiary.TileEntityMekApiary;
import com.ayoshiko.productivebeesgenesis.mek.MachineInventoryNbt;
import com.ayoshiko.productivebeesgenesis.mek.ae2.IAe2InputHost;
import com.ayoshiko.productivebeesgenesis.resource.ResourceHiveHost;
import com.ayoshiko.productivebeesgenesis.resource.ResourceOutputStatus;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.LongArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.UuidArgument;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.network.chat.Component;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod.EventBusSubscriber;

import java.math.BigDecimal;

/** 恢复只接受当前已加载宿主和请求身份。管理员必须先核验两端，不授予自动补发。 */
@EventBusSubscriber(modid = ProductiveBeesGenesis.MOD_ID)
public final class OutputRecoveryCommands {
    private OutputRecoveryCommands() {}
    @SubscribeEvent public static void register(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("pbgoutput").requires(s -> s.hasPermission(2))
                .then(Commands.argument("pos", BlockPosArgument.blockPos())
                        .then(Commands.literal("status").executes(c -> execute(c, "status")))
                        .then(Commands.literal("retry-data").executes(c -> execute(c, "retry")))
                        .then(Commands.literal("upgrade-data").then(Commands.argument("request", UuidArgument.uuid())
                                .then(Commands.argument("page", IntegerArgumentType.integer(1))
                                        .executes(c -> execute(c, "upgrade-data")))))
                        .then(Commands.literal("confirm-upgrade-settled")
                                .then(Commands.argument("request", UuidArgument.uuid())
                                        .executes(c -> execute(c, "upgrade-settled"))))
                        .then(Commands.literal("resolve-input").then(Commands.argument("request", UuidArgument.uuid())
                                .then(Commands.argument("transferred", LongArgumentType.longArg(0))
                                        .executes(c -> execute(c, "resolve-input")))))
                        .then(Commands.literal("resolve").then(Commands.argument("request", UuidArgument.uuid())
                                .then(Commands.argument("accepted", LongArgumentType.longArg(0))
                                        .executes(c -> execute(c, "resolve")))))
                        .then(Commands.literal("confirm-source-settled")
                                .then(Commands.argument("request", UuidArgument.uuid())
                                        .executes(c -> execute(c, "source-settled"))))
                        .then(Commands.literal("resolve-energy").then(Commands.argument("request", UuidArgument.uuid())
                                .then(Commands.argument("transferred", StringArgumentType.word())
                                        .executes(c -> execute(c, "resolve-energy")))))
                        .then(Commands.literal("confirm-centrifuge-payment")
                                .then(Commands.argument("request", UuidArgument.uuid())
                                        .executes(c -> execute(c, "centrifuge-payment"))))
                        .then(Commands.literal("confirm-smelting-settled")
                                .then(Commands.argument("request", UuidArgument.uuid())
                                        .executes(c -> execute(c, "smelting-settled"))))
                        .then(Commands.literal("confirm-production-settled")
                                .then(Commands.argument("request", UuidArgument.uuid())
                                        .executes(c -> execute(c, "settled"))))));
    }

    private static com.ayoshiko.productivebeesgenesis.mek.PbRecipeProcessor centrifuge(net.minecraft.world.level.block.entity.BlockEntity tile) {
        if (tile instanceof com.ayoshiko.productivebeesgenesis.mek.TileEntityMekCentrifuge basic) {
            return basic.productivebeesgenesis$getPbProcessor();
        }
        if (tile instanceof com.ayoshiko.productivebeesgenesis.mek.IFactoryPbDelegateAccess factory) {
            return factory.productivebeesgenesis$getPbProcessor();
        }
        return null;
    }

    private static int execute(com.mojang.brigadier.context.CommandContext<net.minecraft.commands.CommandSourceStack> context, String action) {
        try {
            var source = context.getSource();
            var pos = BlockPosArgument.getLoadedBlockPos(context, "pos");
            var tile = source.getLevel().getBlockEntity(pos);
            var custody = OutputCustody.of(tile);
            if (source.getEntity() instanceof net.minecraft.server.level.ServerPlayer player
                    && (player.isSpectator() || player.distanceToSqr(pos.getCenter()) > 64
                    || !mekanism.common.util.SecurityUtils.get().canAccess(player,tile))) {
                throw new IllegalStateException("Machine access denied");
            }
            if ("upgrade-data".equals(action)) {
                if (!(tile instanceof TileEntityMekApiary apiary)) throw new IllegalStateException("Not an apiary");
                var recovery = apiary.upgradeRecovery();
                if (!UuidArgument.getUuid(context, "request").equals(recovery.request()))
                    throw new IllegalStateException("Stale or invalid upgrade request");
                String text = recovery.snapshot().toString();
                int page = IntegerArgumentType.getInteger(context, "page");
                int pages = Math.max(1, (text.length() + 2047) / 2048);
                if (page > pages) throw new IllegalArgumentException("Invalid upgrade page");
                int start = (page - 1) * 2048;
                source.sendSuccess(() -> Component.translatable("command.productivebeesgenesis.output.upgrade_data",
                        page, pages, text.substring(start, Math.min(text.length(), start + 2048))), false);
                return 1;
            } else if ("upgrade-settled".equals(action)) {
                if (!(tile instanceof TileEntityMekApiary apiary)) throw new IllegalStateException("Not an apiary");
                apiary.upgradeRecovery().acknowledgeSettled(UuidArgument.getUuid(context, "request"));
            } else if ("resolve-input".equals(action)) {
                if (!(tile instanceof IAe2InputHost host)) throw new IllegalStateException("Not an input host");
                var pending = host.productivebeesgenesis$getAe2StateHolder().getPendingItemBuffer();
                pending.transfer().resolve(UuidArgument.getUuid(context, "request"),
                        LongArgumentType.getLong(context, "transferred"), pending, source.getLevel().getGameTime());
                tile.setChanged();
            } else if ("resolve-energy".equals(action)) {
                if (!(tile instanceof IAe2InputHost host)) throw new IllegalStateException("Not an energy host");
                String amount = StringArgumentType.getString(context, "transferred");
                if (amount.length() > 128) throw new IllegalArgumentException("Energy amount is too long");
                host.productivebeesgenesis$getAe2StateHolder().getEnergyTransfer().resolve(
                        UuidArgument.getUuid(context, "request"), new BigDecimal(amount));
                tile.setChanged();
            } else if ("centrifuge-payment".equals(action)) {
                var processor = centrifuge(tile);
                if (processor == null) throw new IllegalStateException("Not a centrifuge");
                processor.confirmPaymentSettled(UuidArgument.getUuid(context, "request"));
            } else if ("smelting-settled".equals(action)) {
                var processor = centrifuge(tile);
                if (processor == null) throw new IllegalStateException("Not a centrifuge");
                processor.confirmSmeltingSettled(UuidArgument.getUuid(context, "request"));
            } else if ("source-settled".equals(action)) {
                custody.request(UuidArgument.getUuid(context, "request")).confirmSourceSettled(UuidArgument.getUuid(context, "request"));
            } else if ("resolve".equals(action)) custody.request(UuidArgument.getUuid(context, "request")).resolve(UuidArgument.getUuid(context, "request"), LongArgumentType.getLong(context, "accepted"));
            else if ("settled".equals(action)) {
                if (!(tile instanceof TileEntityMekApiary apiary)) throw new IllegalStateException("Not an apiary");
                apiary.productionState().acknowledgeSettled(UuidArgument.getUuid(context, "request"));
            } else if ("retry".equals(action)) {
                custody.retryDecode(source.registryAccess());
                if (tile instanceof TileEntityMekApiary apiary) apiary.retryOutputData();
                var processor = centrifuge(tile);
                if (processor != null) processor.retrySmeltingData(source.registryAccess());
                if (tile instanceof IAe2InputHost host) {
                    host.productivebeesgenesis$getAe2StateHolder().retryInputFilterData();
                    host.productivebeesgenesis$getAe2StateHolder().getOutputLedger().retryDecode();
                    tile.setChanged();
                }
            }
            if (MachineInventoryNbt.blocked(tile)) {
                source.sendSuccess(() -> Component.translatable("command.productivebeesgenesis.output.inventory"), false);
            }
            for (OutputCustody record : custody.requests()) {
                source.sendSuccess(() -> Component.translatable("command.productivebeesgenesis.output.status",
                        String.valueOf(record.sequence()), record.amount(), record.destination(), record.failure()), false);
                if (record.sourceDebitPending() > 0) {
                    source.sendSuccess(() -> Component.translatable("command.productivebeesgenesis.output.source_debit",
                            record.sourceDebitPending(), record.sourceDebitUnknown()), false);
                }
            }
            var processor = centrifuge(tile);
            if (processor != null) {
                if (processor.hasInvalidSmeltingData()) {
                    source.sendSuccess(() -> Component.translatable("command.productivebeesgenesis.output.invalid_smelting"), false);
                }
                for (var payment : processor.paymentStatus()) {
                    source.sendSuccess(() -> Component.translatable("command.productivebeesgenesis.output.centrifuge_payment",
                            payment.lane() + 1, payment.request().toString(), payment.energy()), false);
                }
                for (var work : processor.smeltingStatus()) {
                    Component scope = work.lane() < 0
                            ? Component.translatable("command.productivebeesgenesis.output.smelting_shared")
                            : Component.translatable("gui.productivebeesgenesis.centrifuge_lane.lane", work.lane() + 1);
                    source.sendSuccess(() -> Component.translatable("command.productivebeesgenesis.output.smelting",
                            scope, work.request().toString(), work.phase(), work.energy(), work.failure()), false);
                }
            }
            if (tile instanceof IAe2InputHost host) {
                var holder = host.productivebeesgenesis$getAe2StateHolder();
                if (holder.getOutputLedger().hasInvalidData()) {
                    source.sendSuccess(() -> Component.translatable("command.productivebeesgenesis.output.invalid_ledger"), false);
                }
                var energy = holder.getEnergyTransfer();
                if (energy.isPresent()) {
                    source.sendSuccess(() -> Component.translatable("command.productivebeesgenesis.output.energy",
                            String.valueOf(energy.request()), energy.phase(), energy.source(),
                            energy.requestedFe(), energy.retainedJoules(), energy.offeredCredit()), false);
                }
                if (energy.legacyRequest() != null) {
                    source.sendSuccess(() -> Component.translatable("command.productivebeesgenesis.output.energy_legacy",
                            energy.legacyRequest().toString(), energy.legacyRequestedFe()), false);
                }
                var pending = holder.getPendingItemBuffer();
                if (host.productivebeesgenesis$getAe2StateHolder().hasDeferredInputFilter()) {
                    source.sendSuccess(() -> Component.translatable("command.productivebeesgenesis.output.input_filter"), false);
                }
                if (pending.isBlocked()) {
                    var transfer = pending.transfer();
                    source.sendSuccess(() -> Component.translatable("command.productivebeesgenesis.output.input",
                            String.valueOf(transfer.request()), transfer.destination(), transfer.knownAmount(),
                            transfer.offeredAmount(), String.valueOf(transfer.fingerprint())), false);
                }
            }
            if (tile instanceof TileEntityMekApiary apiary) {
                for (var request : apiary.productionState().requestStatus()) {
                    source.sendSuccess(() -> Component.translatable("command.productivebeesgenesis.output.production",
                            String.valueOf(request.request()), request.phase(), request.failure()), false);
                }
                if (apiary.upgradeRecovery().blocked()) {
                    var recovery = apiary.upgradeRecovery();
                    source.sendSuccess(() -> Component.translatable("command.productivebeesgenesis.output.upgrade",
                            String.valueOf(recovery.request()), recovery.phase(), recovery.failure()), false);
                }
                var diagnostic = ApiaryOutputDiagnostics.capture(apiary);
                source.sendSuccess(() -> Component.translatable("command.productivebeesgenesis.output.apiary",
                        diagnostic.pendingCycles(), diagnostic.frozenItemKinds(), diagnostic.frozenFluidAmount(),
                        diagnostic.pendingFluidAmount(), diagnostic.bufferGroups(), diagnostic.bufferLimit(),
                        diagnostic.invalidBuffer(), diagnostic.invalidBees(), diagnostic.invalidFluid(),
                        diagnostic.occupiedOutputSlots(), diagnostic.outputSlots(),
                        diagnostic.tankAmount(), diagnostic.tankCapacity()), false);
                for (var slot : diagnostic.slots()) {
                    source.sendSuccess(() -> Component.translatable("command.productivebeesgenesis.output.bee",
                            slot.index() + 1, String.valueOf(slot.bee()), Component.translatable(slot.state().translationKey()),
                            slot.paidCycles(), String.valueOf(slot.paidBee())), false);
                }
                if (!diagnostic.retained().isEmpty()) {
                    source.sendSuccess(() -> Component.translatable("command.productivebeesgenesis.output.retained",
                            diagnostic.retained().size()), false);
                    for (var held : diagnostic.retained()) {
                        source.sendSuccess(() -> Component.translatable("command.productivebeesgenesis.output.retained_bee",
                                held.sourceSlot() + 1, String.valueOf(held.bee()), held.cycles()), false);
                    }
                }
            }
            if (source.getEntity() instanceof net.minecraft.server.level.ServerPlayer player
                    && ResourceHiveHost.existing(tile) != null) {
                var state = ResourceHiveHost.existing(tile);
                var status = ResourceOutputStatus.capture(tile, player, -1);
                source.sendSuccess(() -> Component.translatable("command.productivebeesgenesis.output.resources",
                        Component.translatable("resource.productivebeesgenesis.status."
                                + status.state().name().toLowerCase(java.util.Locale.ROOT)),
                        state.status(), state.meStatus(), String.valueOf(state.reference())), false);
            }
            if (!"status".equals(action)) ProductiveBeesGenesis.LOGGER.warn("Output recovery actor={} pos={} action={}",
                    source.getTextName(), pos, action);
            return 1;
        } catch (Exception error) {
            context.getSource().sendFailure(Component.translatable("command.productivebeesgenesis.output.failed", error.getMessage()));
            return 0;
        }
    }
}
