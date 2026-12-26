package com.ayoshiko.productivebeesgenesis.client.render.cosmic;

import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.block.model.ItemOverrides;
import net.minecraft.client.renderer.block.model.ItemTransforms;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/** Delegates an item model while removing its baked-item tint from quads. */
final class BakedModelWithoutItemTint implements BakedModel {
	private final BakedModel wrapped;
	private final Map<List<BakedQuad>, List<BakedQuad>> untintedCache =
			Collections.synchronizedMap(new IdentityHashMap<>());

	BakedModelWithoutItemTint(BakedModel wrapped) {
		this.wrapped = wrapped;
	}

	@Override
	@NotNull
	public List<BakedQuad> getQuads(@Nullable BlockState state, @Nullable Direction side, @NotNull RandomSource rand) {
		return removeTint(wrapped.getQuads(state, side, rand));
	}

	@Override
	public boolean useAmbientOcclusion() {
		return wrapped.useAmbientOcclusion();
	}

	@Override
	public boolean isGui3d() {
		return wrapped.isGui3d();
	}

	@Override
	public boolean usesBlockLight() {
		return wrapped.usesBlockLight();
	}

	@Override
	public boolean isCustomRenderer() {
		return wrapped.isCustomRenderer();
	}

	@Override
	@NotNull
	public TextureAtlasSprite getParticleIcon() {
		return wrapped.getParticleIcon();
	}

	@Override
	@NotNull
	public ItemTransforms getTransforms() {
		return wrapped.getTransforms();
	}

	@Override
	@NotNull
	public ItemOverrides getOverrides() {
		return wrapped.getOverrides();
	}

	@Override
	public List<RenderType> getRenderTypes(ItemStack stack, boolean fabulous) {
		return wrapped.getRenderTypes(stack, fabulous);
	}

	private List<BakedQuad> removeTint(List<BakedQuad> quads) {
		List<BakedQuad> cached = untintedCache.get(quads);
		if (cached != null) {
			return cached;
		}

		List<BakedQuad> result = null;
		for (int i = 0; i < quads.size(); i++) {
			BakedQuad quad = quads.get(i);
			if (!quad.isTinted()) {
				if (result != null) {
					result.add(quad);
				}
				continue;
			}
			if (result == null) {
				result = new ArrayList<>(quads.size());
				result.addAll(quads.subList(0, i));
			}
			result.add(new BakedQuad(quad.getVertices().clone(), -1, quad.getDirection(), quad.getSprite(),
					quad.isShade(), quad.hasAmbientOcclusion()));
		}

		List<BakedQuad> sanitized = result == null ? quads : List.copyOf(result);
		untintedCache.put(quads, sanitized);
		return sanitized;
	}
}
