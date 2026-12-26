package com.ayoshiko.productivebeesgenesis.mixin.client;

import com.ayoshiko.productivebeesgenesis.authoring.BeeDesignerIdentity;
import com.ayoshiko.productivebeesgenesis.client.render.cosmic.MyriadCombModelData;
import com.ayoshiko.productivebeesgenesis.util.PBConstants;
import cy.jdkdigital.productivebees.common.block.entity.CombBlockBlockEntity;
import net.minecraftforge.client.model.data.ModelData;
import net.minecraftforge.common.extensions.IForgeBlockEntity;
import org.spongepowered.asm.mixin.Mixin;

/** 仅为 PB12 的万象创世蜜脾块提供 Forge 模型数据，原始身份和存档保持不变。 */
@Mixin(value = CombBlockBlockEntity.class, remap = false)
public abstract class IBlockEntityExtensionMixin implements IForgeBlockEntity {

	@Override
	public ModelData getModelData() {
		// PB12 在方块实体首次同步前可能没有类型。只读已确认的迁移，未决身份沿用普通模型。
		String type = BeeDesignerIdentity.migrate(((CombBlockBlockEntity) (Object) this).getCombType());
		if (!PBConstants.MYRIADCREATIONS_TYPE_STRING.equals(type)) {
			return ModelData.EMPTY;
		}
		return ModelData.builder().with(MyriadCombModelData.COMB_TYPE, PBConstants.MYRIADCREATIONS_TYPE).build();
	}
}
