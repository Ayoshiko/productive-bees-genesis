package com.ayoshiko.productivebeesgenesis.client.render.cosmic;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.world.item.ItemDisplayContext;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CosmicLifecycleTest {
	@Test
	void onlyMainPassHandRenderingCanBeDeferred() {
		boolean inventory = CosmicShaders.cosmicInventoryRender;
		try {
			CosmicShaders.cosmicInventoryRender = false;
			for (var context : ItemDisplayContext.values()) {
				assertFalse(IrisCompat.shouldDefer(context, IrisCompat.Pass.SHADOW));
				assertFalse(IrisCompat.shouldDefer(context, IrisCompat.Pass.UNAVAILABLE));
				assertFalse(IrisCompat.shouldDefer(context, IrisCompat.Pass.VANILLA));
			}
			assertTrue(IrisCompat.shouldDefer(ItemDisplayContext.THIRD_PERSON_RIGHT_HAND, IrisCompat.Pass.MAIN));
			assertTrue(IrisCompat.shouldDefer(ItemDisplayContext.FIRST_PERSON_LEFT_HAND, IrisCompat.Pass.MAIN));
			assertFalse(IrisCompat.shouldDefer(ItemDisplayContext.GUI, IrisCompat.Pass.MAIN));
			CosmicShaders.cosmicInventoryRender = true;
			assertFalse(IrisCompat.shouldDefer(ItemDisplayContext.FIRST_PERSON_LEFT_HAND, IrisCompat.Pass.MAIN));
		} finally {
			CosmicShaders.cosmicInventoryRender = inventory;
		}
	}

	@Test
	void replayRequiresCurrentFrameCurrentResourcesAndMainPass() {
		var call = CosmicRenderCall.obtain(null, null, ItemDisplayContext.THIRD_PERSON_RIGHT_HAND,
				new PoseStack(), 0, 0, new Matrix4f(), new Matrix4f());
		try {
			call.frame = 12;
			call.resourceGeneration = 7;
			call.pass = IrisCompat.Pass.MAIN;
			assertTrue(CosmicRenderQueue.belongsToFrame(call, 12, 7, IrisCompat.Pass.MAIN));
			assertFalse(CosmicRenderQueue.belongsToFrame(call, 13, 7, IrisCompat.Pass.MAIN));
			assertFalse(CosmicRenderQueue.belongsToFrame(call, 12, 8, IrisCompat.Pass.MAIN));
			assertFalse(CosmicRenderQueue.belongsToFrame(call, 12, 7, IrisCompat.Pass.SHADOW));
			call.pass = IrisCompat.Pass.SHADOW;
			assertFalse(CosmicRenderQueue.belongsToFrame(call, 12, 7, IrisCompat.Pass.MAIN));
		} finally {
			CosmicRenderCall.release(call);
		}
		assertNull(call.context);
		assertNull(call.pass);
		assertNull(call.vertexSorting);
	}
}
