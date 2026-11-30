package com.ayoshiko.productivebeesgenesis.mixin.beehive;

import com.ayoshiko.productivebeesgenesis.MyriadCreationsEventHandler;
import com.ayoshiko.productivebeesgenesis.authoring.BeeDesignerIdentity;
import com.ayoshiko.productivebeesgenesis.authoring.BeeDesignerLifecycle;
import cy.jdkdigital.productivebees.common.block.entity.AdvancedBeehiveBlockEntityAbstract;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.entity.BeehiveBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;

/** 模拟升级在开始新周期前停止已删除蜂种；已完成的正常交付继续使用原配方。 */
@Mixin(value=AdvancedBeehiveBlockEntityAbstract.class,remap=false)
public abstract class DesignerRetiredSimulationMixin {

	@Inject(method = "simulateBee", at = @At("HEAD"), cancellable = true)
	private static void productivebeesgenesis$retiredSimulation(ServerLevel level, BlockPos pos, BlockState state,
			AdvancedBeehiveBlockEntityAbstract hive, AdvancedBeehiveBlockEntityAbstract.Inhabitant occupant, org.spongepowered.asm.mixin.injection.callback.CallbackInfo result) {
		String type = occupant.nbt.getString("type");
		if (productivebeesgenesis$productionDisabled(type)) {
			result.cancel();
		}
	}
	@Inject(method = "releaseBee", at = @At("HEAD"), cancellable = true)
	private static void productivebeesgenesis$holdDisabledDelivery(ServerLevel level, BlockPos pos, BlockState state,
			AdvancedBeehiveBlockEntityAbstract hive, CompoundTag occupant, List<Entity> released,
			BeehiveBlockEntity.BeeReleaseStatus status, CallbackInfoReturnable<Boolean> result) {
		if (status == BeehiveBlockEntity.BeeReleaseStatus.HONEY_DELIVERED
				&& productivebeesgenesis$productionDisabled(occupant.getString("type"))) {
			result.setReturnValue(false);
		}
	}

	@org.spongepowered.asm.mixin.Unique
	private static boolean productivebeesgenesis$productionDisabled(String type) {
		ResourceLocation id = ResourceLocation.tryParse(BeeDesignerIdentity.migrate(type));
		return BeeDesignerIdentity.failure(type) != null || BeeDesignerLifecycle.deleted(id)
				|| MyriadCreationsEventHandler.isMyriadCreationsDisabled(id);
	}
}
