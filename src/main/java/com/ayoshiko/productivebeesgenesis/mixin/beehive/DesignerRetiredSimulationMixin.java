package com.ayoshiko.productivebeesgenesis.mixin.beehive;

import com.ayoshiko.productivebeesgenesis.MyriadCreationsEventHandler;
import com.ayoshiko.productivebeesgenesis.authoring.BeeDesignerIdentity;
import com.ayoshiko.productivebeesgenesis.authoring.BeeDesignerLifecycle;
import com.ayoshiko.productivebeesgenesis.authoring.BeeDesignerSources;
import com.ayoshiko.productivebeesgenesis.util.PBConstants;
import com.google.common.collect.Iterators;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import cy.jdkdigital.productivebees.common.block.entity.AdvancedBeehiveBlockEntity;
import cy.jdkdigital.productivebees.common.block.entity.AdvancedBeehiveBlockEntityAbstract;
import cy.jdkdigital.productivebees.common.block.entity.AdvancedBeehiveBlockEntityAbstract.Inhabitant;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.entity.BeehiveBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Iterator;
import java.util.List;

/** 暂停禁用万象及迁移未决的居民，保留紧急取回路径。 */
@Mixin(value = AdvancedBeehiveBlockEntityAbstract.class, remap = false)
public abstract class DesignerRetiredSimulationMixin {
	/** PB12 放飞后会把完整快照写回蜂巢。只过滤迭代器，避免其他蜜蜂离巢时丢失暂停的居民。 */
	@ModifyExpressionValue(method = "lambda$tickBees$1", at = @At(value = "INVOKE",
			target = "Ljava/util/concurrent/CopyOnWriteArrayList;iterator()Ljava/util/Iterator;"), require = 1)
	private static Iterator<Inhabitant> productivebeesgenesis$activeResidents(Iterator<Inhabitant> residents,
			AdvancedBeehiveBlockEntityAbstract hive) {
		boolean holdRetired = !BeeDesignerSources.deleted.isEmpty()
				&& hive instanceof AdvancedBeehiveBlockEntity advanced && advanced.isSim();
		if (!holdRetired && MyriadCreationsEventHandler.isMyriadCreationsEnabled() && !BeeDesignerIdentity.hasMigrations()) {
			return residents;
		}
		return Iterators.filter(residents, occupant -> {
			if (productivebeesgenesis$productionDisabled(occupant.nbt.getString("type"), holdRetired)) {
				return false;
			}
			// PB12 的生产预检直接读居民 NBT，已确认的迁移需在预检前生效。
			if ("productivebees:configurable_bee".equals(occupant.nbt.getString("id"))) {
				BeeDesignerIdentity.migrateBeeData(occupant.nbt);
			}
			return true;
		});
	}

	@Inject(method = "simulateBee", at = @At("HEAD"), cancellable = true)
	private static void productivebeesgenesis$retiredSimulation(ServerLevel level, BlockPos pos, BlockState state,
			AdvancedBeehiveBlockEntityAbstract hive, Inhabitant occupant, CallbackInfo result) {
		String type = occupant.nbt.getString("type");
		if (productivebeesgenesis$productionDisabled(type, true)) {
			result.cancel();
		}
	}

	@Inject(method = "releaseBee", at = @At("HEAD"), cancellable = true)
	private static void productivebeesgenesis$holdDisabledDelivery(ServerLevel level, BlockPos pos, BlockState state,
			AdvancedBeehiveBlockEntityAbstract hive, CompoundTag occupant, List<Entity> released,
			BeehiveBlockEntity.BeeReleaseStatus status, CallbackInfoReturnable<Boolean> result) {
		// 退役蜂仍能交付已采好的花蜜，禁用万象及迁移未决的蜂只允许取回。
		if (status == BeehiveBlockEntity.BeeReleaseStatus.HONEY_DELIVERED
				&& productivebeesgenesis$productionDisabled(occupant.getString("type"), false)) {
			result.setReturnValue(false);
		}
	}

	@Unique
	private static boolean productivebeesgenesis$productionDisabled(String type, boolean simulation) {
		String current = BeeDesignerIdentity.migrate(type);
		return BeeDesignerIdentity.failure(type) != null
				|| !MyriadCreationsEventHandler.isMyriadCreationsEnabled() && PBConstants.MYRIADCREATIONS_TYPE_STRING.equals(current)
				|| simulation && BeeDesignerLifecycle.deleted(ResourceLocation.tryParse(current));
	}
}
