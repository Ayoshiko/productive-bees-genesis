package com.ayoshiko.productivebeesgenesis.client.render;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.VertexSorting;
import net.minecraft.client.renderer.ShaderInstance;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;

/**
 * 蜂体预览和延迟星空效果会临时切换着色与光照状态；退出时恢复调用前的渲染状态。
 * 采集与恢复都必须发生在渲染线程，避免后续控件受到实体渲染状态污染。
 */
public final class RenderStateSnapshot implements AutoCloseable {
	private final Matrix4f projection;
	private final Matrix4f modelView;
	private final Matrix4f textureMatrix;
	private final VertexSorting sorting;
	private final ShaderInstance shader;
	private final float[] shaderColor;
	private final int activeTexture;
	private final int[] shaderTextures = new int[3];
	private final int[] textureBindings = new int[3];
	private final boolean depth;
	private final boolean depthWrite;
	private final int depthFunction;
	private final boolean blend;
	private final int blendSourceRgb;
	private final int blendDestRgb;
	private final int blendSourceAlpha;
	private final int blendDestAlpha;
	private final int blendEquationRgb;
	private final int blendEquationAlpha;
	private final boolean cull;
	private final boolean polygonOffset;
	private final float polygonFactor;
	private final float polygonUnits;
	private final boolean scissor;
	private final int[] scissorBox = new int[4];
	private final int[] viewport = new int[4];
	private final int[] colorWrite = new int[4];
	private final int drawFramebuffer;
	private final int readFramebuffer;

	public RenderStateSnapshot() {
		RenderSystem.assertOnRenderThread();
		projection = new Matrix4f(RenderSystem.getProjectionMatrix());
		modelView = new Matrix4f(RenderSystem.getModelViewMatrix());
		textureMatrix = new Matrix4f(RenderSystem.getTextureMatrix());
		sorting = RenderSystem.getVertexSorting();
		shader = RenderSystem.getShader();
		shaderColor = RenderSystem.getShaderColor().clone();
		activeTexture = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
		depth = GL11.glIsEnabled(GL11.GL_DEPTH_TEST);
		depthWrite = GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK);
		depthFunction = GL11.glGetInteger(GL11.GL_DEPTH_FUNC);
		blend = GL11.glIsEnabled(GL11.GL_BLEND);
		blendSourceRgb = GL11.glGetInteger(GL14.GL_BLEND_SRC_RGB);
		blendDestRgb = GL11.glGetInteger(GL14.GL_BLEND_DST_RGB);
		blendSourceAlpha = GL11.glGetInteger(GL14.GL_BLEND_SRC_ALPHA);
		blendDestAlpha = GL11.glGetInteger(GL14.GL_BLEND_DST_ALPHA);
		blendEquationRgb = GL11.glGetInteger(GL20.GL_BLEND_EQUATION_RGB);
		blendEquationAlpha = GL11.glGetInteger(GL20.GL_BLEND_EQUATION_ALPHA);
		cull = GL11.glIsEnabled(GL11.GL_CULL_FACE);
		polygonOffset = GL11.glIsEnabled(GL11.GL_POLYGON_OFFSET_FILL);
		polygonFactor = GL11.glGetFloat(GL11.GL_POLYGON_OFFSET_FACTOR);
		polygonUnits = GL11.glGetFloat(GL11.GL_POLYGON_OFFSET_UNITS);
		scissor = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
		drawFramebuffer = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
		readFramebuffer = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
		GL11.glGetIntegerv(GL11.GL_SCISSOR_BOX, scissorBox);
		GL11.glGetIntegerv(GL11.GL_VIEWPORT, viewport);
		GL11.glGetIntegerv(GL11.GL_COLOR_WRITEMASK, colorWrite);
		// 实体预览只用到纹理、叠加层与光照贴图三个纹理单元。
		for (int unit = 0; unit < textureBindings.length; unit++) {
			shaderTextures[unit] = RenderSystem.getShaderTexture(unit);
			RenderSystem.activeTexture(GL13.GL_TEXTURE0 + unit);
			textureBindings[unit] = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
		}
		RenderSystem.activeTexture(activeTexture);
	}

	@Override
	public void close() {
		BufferUploader.reset();
		ShaderInstance current = RenderSystem.getShader();
		if (current != null) {
			current.clear();
		}
		RenderSystem.setProjectionMatrix(projection, sorting);
		RenderSystem.getModelViewStack().last().pose().set(modelView);
		RenderSystem.applyModelViewMatrix();
		RenderSystem.setTextureMatrix(textureMatrix);
		RenderSystem.setShaderColor(shaderColor[0], shaderColor[1], shaderColor[2], shaderColor[3]);
		for (int unit = 0; unit < shaderTextures.length; unit++) {
			RenderSystem.setShaderTexture(unit, shaderTextures[unit]);
		}
		RenderSystem.setShader(() -> shader);
		if (shader != null) {
			shader.apply();
		}
		for (int unit = 0; unit < textureBindings.length; unit++) {
			RenderSystem.activeTexture(GL13.GL_TEXTURE0 + unit);
			RenderSystem.bindTexture(textureBindings[unit]);
		}
		RenderSystem.activeTexture(activeTexture);
		GlStateManager._glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, drawFramebuffer);
		GlStateManager._glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, readFramebuffer);
		RenderSystem.viewport(viewport[0], viewport[1], viewport[2], viewport[3]);
		RenderSystem.depthFunc(depthFunction);
		RenderSystem.depthMask(depthWrite);
		if (depth) {
			RenderSystem.enableDepthTest();
		} else {
			RenderSystem.disableDepthTest();
		}
		RenderSystem.blendFuncSeparate(blendSourceRgb, blendDestRgb, blendSourceAlpha, blendDestAlpha);
		GL20.glBlendEquationSeparate(blendEquationRgb, blendEquationAlpha);
		if (blend) {
			RenderSystem.enableBlend();
		} else {
			RenderSystem.disableBlend();
		}
		if (cull) {
			RenderSystem.enableCull();
		} else {
			RenderSystem.disableCull();
		}
		RenderSystem.polygonOffset(polygonFactor, polygonUnits);
		if (polygonOffset) {
			RenderSystem.enablePolygonOffset();
		} else {
			RenderSystem.disablePolygonOffset();
		}
		RenderSystem.colorMask(colorWrite[0] != 0, colorWrite[1] != 0, colorWrite[2] != 0, colorWrite[3] != 0);
		if (scissor) {
			RenderSystem.enableScissor(scissorBox[0], scissorBox[1], scissorBox[2], scissorBox[3]);
		} else {
			RenderSystem.disableScissor();
		}
	}
}
