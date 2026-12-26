package com.ayoshiko.productivebeesgenesis.client.render.cosmic;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.block.model.ItemOverrides;
import net.minecraft.client.renderer.block.model.ItemTransforms;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class BakedModelWithoutItemTintTest {
	@Test
	@DisplayName("Myriad's animated egg texture is not multiplied by PB bee colors")
	void removesTintFromTheWrappedEggModelWithoutMutatingItsSource() {
		BakedQuad originalQuad = new BakedQuad(new int[32], 2, Direction.SOUTH, null, true, true);
		List<BakedQuad> originalQuads = List.of(originalQuad);
		BakedModel originalModel = new BakedModel() {
			@Override
			public List<BakedQuad> getQuads(BlockState state, Direction side, RandomSource rand) {
				return originalQuads;
			}

			@Override
			public boolean useAmbientOcclusion() {
				return true;
			}

			@Override
			public boolean isGui3d() {
				return false;
			}

			@Override
			public boolean usesBlockLight() {
				return true;
			}

			@Override
			public boolean isCustomRenderer() {
				return false;
			}

			@Override
			public TextureAtlasSprite getParticleIcon() {
				return null;
			}

			@Override
			public ItemOverrides getOverrides() {
				return ItemOverrides.EMPTY;
			}

			@Override
			public ItemTransforms getTransforms() {
				return ItemTransforms.NO_TRANSFORMS;
			}

			@Override
			public List<RenderType> getRenderTypes(net.minecraft.world.item.ItemStack stack, boolean fabulous) {
				return List.of();
			}
		};
		BakedModelWithoutItemTint myriadModel = new BakedModelWithoutItemTint(originalModel);

		BakedQuad eggQuad = myriadModel.getQuads(null, null, RandomSource.create(7L)).get(0);
		assertFalse(eggQuad.isTinted());
		assertEquals(-1, eggQuad.getTintIndex());
		assertTrue(originalQuad.isTinted());
		assertEquals(2, originalQuad.getTintIndex());
		assertSame(eggQuad, myriadModel.getQuads(null, null, RandomSource.create(7L)).get(0),
				"The sanitized baked quad should be reused while this model remains baked");
	}
}
