package com.ayoshiko.portClientSmoke;

import com.google.gson.GsonBuilder;
import com.google.common.collect.ImmutableMap;
import com.ayoshiko.productivebeesgenesis.client.render.RenderStateSnapshot;
import com.ayoshiko.productivebeesgenesis.client.render.cosmic.BakedModelCosmic;
import com.ayoshiko.productivebeesgenesis.client.render.cosmic.BakedModelMyriadComb;
import com.ayoshiko.productivebeesgenesis.client.render.cosmic.BakedModelMyriadCombBlock;
import com.ayoshiko.productivebeesgenesis.client.render.cosmic.BakedModelMyriadSpawnEgg;
import com.ayoshiko.productivebeesgenesis.client.render.cosmic.CosmicShaders;
import com.ayoshiko.productivebeesgenesis.client.render.cosmic.WrappedItemModel;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.SharedConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.AccessibilityOnboardingScreen;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.block.model.ItemOverrides;
import net.minecraft.client.renderer.block.model.ItemTransform;
import net.minecraft.client.renderer.block.model.ItemTransforms;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RegisterClientReloadListenersEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.forgespi.language.IModInfo;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.joml.Vector3f;
import org.lwjgl.opengl.GL11;

import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 检查 Forge 1.20.1 Issue #16 依赖组合的隔离客户端探针。 */
@Mod("genesis_port_client_smoke")
public final class PortClientSmoke {
    private static final int MAX_WAIT_TICKS = 20 *
            (Boolean.getBoolean("genesis.smoke.filters") ? 180 : System.getProperty("genesis.smoke.oculusPack", "").isBlank()
                    && !Boolean.getBoolean("genesis.smoke.designer") ? 60 : 150);
    private static final String ADAPTER =
            "com.sorrowmist.useless.content.recipe.adapters.productivebees.CentrifugeRecipeAdapter";
    private static final String ADAPTER_INTERNAL = ADAPTER.replace('.', '/');
    private static final String UTILS_INTERNAL =
            "com/sorrowmist/useless/content/recipe/adapters/productivebees/ProductiveBeesAdapterUtils";
    private static final String ADAPTER_EXPORT = ADAPTER_INTERNAL + ".class";
    private static final String UTILS_RESOURCE = UTILS_INTERNAL + ".class";

    private final Map<String, Object> report = new LinkedHashMap<>();
    private int ticks;
    private boolean finished;
    private boolean titleScreenReached;
    private boolean profilePrepared;
    private boolean clientTransformsVerified;
    private final PortScreenSmoke screens = new PortScreenSmoke();
    private final PortDesignerPreviewSmoke designer = new PortDesignerPreviewSmoke();
    private final PortFilterMultiplayerSmoke filters = new PortFilterMultiplayerSmoke();
    private final PortOculusWorldSmoke world = new PortOculusWorldSmoke();
    private boolean screensCompleted;
    private static volatile boolean firstClientResourceReloadCompleted;

    public PortClientSmoke() {
        report.put("minecraftExpected", "1.20.1");
        report.put("forgeExpected", System.getProperty("genesis.smoke.forgeVersion", "47.4.0"));
        report.put("dependencies", new LinkedHashMap<String, Object>());
        report.put("mixinEvidence", new LinkedHashMap<String, Object>());
        report.put("shaderEvidence", new LinkedHashMap<String, Object>());
        FMLJavaModLoadingContext.get().getModEventBus().addListener(this::onRegisterReloadListeners);
        MinecraftForge.EVENT_BUS.register(this);
    }

    private void onRegisterReloadListeners(RegisterClientReloadListenersEvent event) {
        event.registerReloadListener((net.minecraft.server.packs.resources.ResourceManagerReloadListener)
                manager -> firstClientResourceReloadCompleted = true);
    }

    @SubscribeEvent
    public void beforeScreenRender(net.minecraftforge.client.event.ScreenEvent.Render.Pre event) {
        if (!finished) screens.beforeRender(event);
    }

    @SubscribeEvent
    public void onScreenRendered(net.minecraftforge.client.event.ScreenEvent.Render.Post event) {
        if (finished) return;
        try {
            screens.rendered(event);
        } catch (Throwable failure) {
            failure.printStackTrace();
            fail(failure.toString());
        }
    }

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        if (finished || event.phase != TickEvent.Phase.END) {
            return;
        }

        ticks++;
        Minecraft minecraft = Minecraft.getInstance();
        report.put("lastObservedScreen", minecraft.screen == null
                ? "none"
                : minecraft.screen.getClass().getName());
        report.put("firstClientResourceReloadCompleted", firstClientResourceReloadCompleted);
        if (minecraft.screen != null
                && "net.minecraftforge.client.gui.LoadingErrorScreen".equals(
                        minecraft.screen.getClass().getName())) {
            captureLoadingErrors(minecraft.screen);
            fail("Forge displayed LoadingErrorScreen: " + report.get("modLoadingErrors"));
            return;
        }
        if (minecraft.screen instanceof AccessibilityOnboardingScreen onboarding) {
            report.put("accessibilityOnboardingDismissed", true);
            onboarding.onClose();
            return;
        }
        if (!titleScreenReached && minecraft.screen instanceof TitleScreen) {
            titleScreenReached = true;
            report.put("titleScreenReached", true);
        }
        if (!titleScreenReached) {
            if (ticks >= MAX_WAIT_TICKS) {
                fail("Timed out waiting for TitleScreen after " + MAX_WAIT_TICKS + " client ticks");
            }
            return;
        }

        try {
            if (!profilePrepared) {
                verifyProfileAndMixin(minecraft);
                profilePrepared = true;
            }
            if (firstClientResourceReloadCompleted) {
                if (!clientTransformsVerified) {
                    verifyWrappedItemTransforms();
                    verifyAtlas(minecraft);
                    verifyRenderState();
                    clientTransformsVerified = true;
                }
                Map<String, Object> shaders = shaderEvidence();
                report.put("shaderEvidence", shaders);
                if (allShadersReady(shaders)) {
                    if (Boolean.getBoolean("genesis.smoke.filters")) {
                        if (!filters.advance(minecraft, report)) {
                            check(ticks < MAX_WAIT_TICKS, "Timed out waiting for the two filter clients");
                            return;
                        }
                        report.put("resourceReloadCompleted", true);
                        report.put("waitTicks", ticks);
                        report.put("passed", true);
                        report.put("failure", null);
                        finish(minecraft, 0);
                        return;
                    }
                    if (!screensCompleted) {
                        if (minecraft.getOverlay() != null || !screens.advance(minecraft, report)) {
                            check(ticks < MAX_WAIT_TICKS, "Timed out waiting for client screen rendering");
                            return;
                        }
                        screensCompleted = true;
                    }
                    if (!designer.advance(minecraft, report)) {
                        check(ticks < MAX_WAIT_TICKS, "Timed out waiting for the designer preview");
                        return;
                    }
                    if (!world.advance(minecraft, report)) {
                        check(ticks < MAX_WAIT_TICKS, "Timed out waiting for the Oculus world");
                        return;
                    }
                    report.put("resourceReloadCompleted", true);
                    report.put("waitTicks", ticks);
                    report.put("passed", true);
                    report.put("failure", null);
                    finish(minecraft, 0);
                    return;
                }
            }
            if (ticks >= MAX_WAIT_TICKS) {
                report.put("resourceReloadCompleted", firstClientResourceReloadCompleted);
                fail("Timed out waiting for first client resource reload and all required shaders");
            }
        } catch (Throwable failure) {
            failure.printStackTrace();
            fail(failure.getClass().getName() + ": " + failure.getMessage());
        }
    }

    private void captureLoadingErrors(Object screen) {
        try {
            var errors = screen.getClass().getDeclaredField("modLoadErrors");
            errors.setAccessible(true);
            report.put("modLoadingErrors", String.valueOf(errors.get(screen)));
            var warnings = screen.getClass().getDeclaredField("modLoadWarnings");
            warnings.setAccessible(true);
            List<String> warningDetails = new ArrayList<>();
            for (Object warning : (List<?>) warnings.get(screen)) {
                warningDetails.add(String.valueOf(
                        warning.getClass().getMethod("formatToString").invoke(warning)));
            }
            report.put("modLoadingWarnings", warningDetails);
            var message = screen.getClass().getSuperclass().getDeclaredField("message");
            message.setAccessible(true);
            report.put("loadingScreenMessage", String.valueOf(message.get(screen)));
            for (String fieldName : List.of("errorHeader", "warningHeader")) {
                var header = screen.getClass().getDeclaredField(fieldName);
                header.setAccessible(true);
                report.put(fieldName, String.valueOf(header.get(screen)));
            }
        } catch (ReflectiveOperationException failure) {
            report.put("modLoadingErrorsCaptureFailure", failure.toString());
        }
    }

    private void verifyProfileAndMixin(Minecraft minecraft) throws Exception {
        report.put("minecraftActual", SharedConstants.getCurrentVersion().getName());
        report.put("forgeActual", net.minecraftforge.versions.forge.ForgeVersion.getVersion());
        check("1.20.1".equals(report.get("minecraftActual")),
                "Unexpected Minecraft version " + report.get("minecraftActual"));
        check(report.get("forgeExpected").equals(report.get("forgeActual")),
                "Unexpected Forge version " + report.get("forgeActual"));

        Map<String, Object> dependencies = dependencies();
        report.put("dependencies", dependencies);
        expectVersion(dependencies, "productivebees", "1.20.1-12.6.0");
        expectVersion(dependencies, "useless_mod", "20.2.5.6");
        expectVersion(dependencies, "ae2", "15.4.12");
        expectVersion(dependencies, "guideme", "20.1.15");
        check(!ModList.get().isLoaded("useless_core"),
                "Issue #16 profile unexpectedly loaded useless_core");
        dependencies.put("useless_core", "absent");

        Class.forName(ADAPTER, true, Thread.currentThread().getContextClassLoader());
        report.put("adapterClassLoaded", true);
        report.put("adapterClassLoader",
                Thread.currentThread().getContextClassLoader().toString());

        Map<String, Object> mixinEvidence = inspectExportedAdapter(minecraft.gameDirectory.toPath());
        report.put("mixinEvidence", mixinEvidence);
        check(Boolean.TRUE.equals(mixinEvidence.get("exportFound")),
                "Mixin export for the Useless adapter was not found");
        check(Boolean.TRUE.equals(mixinEvidence.get("convertAllCallsFluidHelper")),
                "Exported convertAll no longer calls ProductiveBeesAdapterUtils.centrifugeFluid");
        check(Boolean.TRUE.equals(mixinEvidence.get("wrapperGenerated")),
                "Expected Mixin wrapper method was not generated in exported adapter");
        check(Boolean.FALSE.equals(mixinEvidence.get("wrapperInvoked")),
                "Mixin wrapper unexpectedly replaced the helper call path");
        check(Boolean.TRUE.equals(mixinEvidence.get("helperHandlesNullFluid")),
                "The Useless fluid helper no longer returns EMPTY for a null output");
    }

    private Map<String, Object> dependencies() {
        Map<String, Object> found = new LinkedHashMap<>();
        for (IModInfo mod : ModList.get().getMods()) {
            found.put(mod.getModId(), mod.getVersion().toString());
        }
        return found;
    }

    private void expectVersion(Map<String, Object> dependencies, String modId, String expected) {
        check(expected.equals(dependencies.get(modId)),
                "Expected " + modId + " " + expected + ", got " + dependencies.get(modId));
    }

    private Map<String, Object> inspectExportedAdapter(Path gameDirectory) throws Exception {
        Path export = gameDirectory.resolve(".mixin.out")
                .resolve("class")
                .resolve(ADAPTER_EXPORT);
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("exportPath", export.toString());
        evidence.put("exportFound", Files.isRegularFile(export));
        if (!Files.isRegularFile(export)) {
            return evidence;
        }

        ClassNode adapter = readClass(Files.newInputStream(export));
        MethodNode convertAll = method(adapter, "convertAll");
        boolean callsHelper = false;
        boolean wrapperInvoked = false;
        boolean wrapperGenerated = false;
        List<String> convertCalls = new ArrayList<>();
        for (MethodNode candidate : adapter.methods) {
            if (candidate.name.contains("genesis$emptyFluid")) {
                wrapperGenerated = true;
            }
            if (!"convertAll".equals(candidate.name)) {
                continue;
            }
            for (AbstractInsnNode instruction : candidate.instructions) {
                if (!(instruction instanceof MethodInsnNode call)) {
                    continue;
                }
                String signature = call.owner + "." + call.name + call.desc;
                convertCalls.add(signature);
                if (UTILS_INTERNAL.equals(call.owner) && "centrifugeFluid".equals(call.name)) {
                    callsHelper = true;
                }
                if (ADAPTER_INTERNAL.equals(call.owner)
                        && call.name.contains("genesis$emptyFluid")) {
                    wrapperInvoked = true;
                }
            }
        }
        evidence.put("exportedClass", adapter.name);
        evidence.put("convertAllMethodFound", convertAll != null);
        evidence.put("convertAllCallsFluidHelper", callsHelper);
        evidence.put("wrapperGenerated", wrapperGenerated);
        evidence.put("wrapperInvoked", wrapperInvoked);
        evidence.put("convertAllMethodCalls", convertCalls);
        evidence.put("helperHandlesNullFluid", helperHandlesNullFluid());
        evidence.put("interpretation",
                "The generated Mixin wrapper is not invoked by convertAll. The real helper path handles a null fluid output.");
        return evidence;
    }

    private boolean helperHandlesNullFluid() throws Exception {
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        try (InputStream stream = loader.getResourceAsStream(UTILS_RESOURCE)) {
            if (stream == null) {
                return false;
            }
            ClassNode utils = readClass(stream);
            MethodNode helper = method(utils, "centrifugeFluid");
            if (helper == null) {
                return false;
            }
            for (AbstractInsnNode instruction : helper.instructions) {
                if (!(instruction instanceof FieldInsnNode field)
                        || field.getOpcode() != org.objectweb.asm.Opcodes.GETFIELD
                        || !"cy/jdkdigital/productivebees/common/recipe/CentrifugeRecipe".equals(field.owner)
                        || !"fluidOutput".equals(field.name)) {
                    continue;
                }
                AbstractInsnNode branch = nextOpcode(instruction);
                AbstractInsnNode emptyStack = nextOpcode(branch);
                AbstractInsnNode emptyReturn = nextOpcode(emptyStack);
                return branch instanceof JumpInsnNode jump
                        && jump.getOpcode() == org.objectweb.asm.Opcodes.IFNONNULL
                        && emptyStack instanceof FieldInsnNode output
                        && output.getOpcode() == org.objectweb.asm.Opcodes.GETSTATIC
                        && "net/minecraftforge/fluids/FluidStack".equals(output.owner)
                        && "EMPTY".equals(output.name)
                        && emptyReturn != null
                        && emptyReturn.getOpcode() == org.objectweb.asm.Opcodes.ARETURN;
            }
            return false;
        }
    }

    private AbstractInsnNode nextOpcode(AbstractInsnNode instruction) {
        if (instruction == null) {
            return null;
        }
        AbstractInsnNode next = instruction.getNext();
        while (next != null && next.getOpcode() < 0) {
            next = next.getNext();
        }
        return next;
    }

    private void verifyAtlas(Minecraft minecraft) {
        check(CosmicShaders.isCosmicAtlasReady(), "Cosmic atlas is missing one or more required sprites");
        float[] uvs = CosmicShaders.getCosmicUvs();
        check(uvs.length == 40, "Cosmic shader requires 10 sprite rectangles");
        var atlas = minecraft.getTextureAtlas(InventoryMenu.BLOCK_ATLAS);
        for (int i = 0; i < 10; ++i) {
            var id = new ResourceLocation("productivebeesgenesis", "misc/cosmic/cosmic_" + i);
            var sprite = atlas.apply(id);
            check(id.equals(sprite.contents().name()), "Missing cosmic sprite " + id);
            float insetU = (sprite.getU1() - sprite.getU0()) / (2 * sprite.contents().width());
            float insetV = (sprite.getV1() - sprite.getV0()) / (2 * sprite.contents().height());
            check(Math.abs(uvs[i * 4] - (sprite.getU0() + insetU)) < 1e-6f
                    && Math.abs(uvs[i * 4 + 1] - (sprite.getV0() + insetV)) < 1e-6f
                    && Math.abs(uvs[i * 4 + 2] - (sprite.getU1() - insetU)) < 1e-6f
                    && Math.abs(uvs[i * 4 + 3] - (sprite.getV1() - insetV)) < 1e-6f,
                    "Invalid half-texel bounds for " + id);
        }
        report.put("cosmicAtlasSprites", 10);
    }

    private void verifyRenderState() {
        float[] color = RenderSystem.getShaderColor().clone();
        boolean depth = GL11.glIsEnabled(GL11.GL_DEPTH_TEST);
        boolean blend = GL11.glIsEnabled(GL11.GL_BLEND);
        try (var snapshot = new RenderStateSnapshot()) {
            RenderSystem.setShaderColor(0.125f, 0.25f, 0.375f, 0.5f);
            if (depth) RenderSystem.disableDepthTest(); else RenderSystem.enableDepthTest();
            if (blend) RenderSystem.disableBlend(); else RenderSystem.enableBlend();
        }
        check(java.util.Arrays.equals(color, RenderSystem.getShaderColor())
                        && depth == GL11.glIsEnabled(GL11.GL_DEPTH_TEST)
                        && blend == GL11.glIsEnabled(GL11.GL_BLEND),
                "Deferred rendering leaked shader color, depth or blend state");
        report.put("renderStateRestored", true);
    }

    private Map<String, Object> shaderEvidence() {
        Map<String, Object> shaders = new LinkedHashMap<>();
        shaders.put("cosmic", CosmicShaders.COSMIC_SHADER != null);
        shaders.put("cosmicArmor", CosmicShaders.COSMIC_ARMOR_SHADER != null);
        shaders.put("hell", CosmicShaders.HELL_SHADER != null);
        shaders.put("allReady", allShadersReady(shaders));
        return shaders;
    }

    private boolean allShadersReady(Map<String, Object> shaders) {
        return Boolean.TRUE.equals(shaders.get("cosmic"))
                && Boolean.TRUE.equals(shaders.get("cosmicArmor"))
                && Boolean.TRUE.equals(shaders.get("hell"));
    }

    /**
     * Mirrors the 1.21.1 Minecraft-tagged model test through Forge 1.20.1's
     * initialized client and native IForgeBakedModel transform entry point.
     */
    private void verifyWrappedItemTransforms() {
        ItemTransform thirdLeft = transform(
                new Vector3f(17.0F, -31.0F, 48.0F), new Vector3f(0.375F, -0.125F, 0.625F),
                new Vector3f(0.75F, 1.25F, 1.5F), new Vector3f(-11.0F, 26.0F, -37.0F));
        ItemTransform thirdRight = transform(
                new Vector3f(-23.0F, 42.0F, -61.0F), new Vector3f(-0.25F, 0.5F, -0.75F),
                new Vector3f(-0.8F, 1.1F, 0.65F), new Vector3f(19.0F, -28.0F, 39.0F));
        ItemTransform firstLeft = transform(
                new Vector3f(13.0F, 29.0F, 43.0F), new Vector3f(0.1F, 0.2F, 0.3F),
                new Vector3f(1.1F, 0.9F, 1.3F), new Vector3f(-7.0F, 11.0F, 23.0F));
        ItemTransform firstRight = transform(
                new Vector3f(-9.0F, 37.0F, -21.0F), new Vector3f(-0.2F, 0.4F, 0.15F),
                new Vector3f(0.7F, 1.4F, 0.95F), new Vector3f(16.0F, -12.0F, 31.0F));
        ItemTransform head = transform(
                new Vector3f(7.0F, -14.0F, 28.0F), new Vector3f(0.3F, -0.1F, 0.2F),
                new Vector3f(0.8F, 1.2F, 1.05F), new Vector3f(3.0F, 8.0F, -6.0F));
        ItemTransform gui = transform(
                new Vector3f(5.0F, 12.0F, -17.0F), new Vector3f(0.05F, 0.15F, -0.25F),
                new Vector3f(1.3F, 0.75F, 0.9F), new Vector3f(4.0F, -8.0F, 12.0F));
        ItemTransform ground = transform(
                new Vector3f(-11.0F, 19.0F, 6.0F), new Vector3f(-0.15F, 0.25F, 0.35F),
                new Vector3f(0.9F, 1.15F, 0.85F), new Vector3f(9.0F, 2.0F, -13.0F));
        ItemTransform fixed = transform(
                new Vector3f(21.0F, -4.0F, 15.0F), new Vector3f(0.2F, -0.3F, 0.1F),
                new Vector3f(1.05F, 0.95F, 1.2F), new Vector3f(-5.0F, 14.0F, 7.0F));
        ItemTransforms transforms = new ItemTransforms(thirdLeft, thirdRight, firstLeft, firstRight,
                head, gui, ground, fixed, ImmutableMap.of());
        BakedModel original = transformedModel(transforms);
        List<WrappedItemModel> models = List.of(
                new TransformProbeModel(original),
                new BakedModelMyriadComb(original, original),
                new BakedModelMyriadCombBlock(original, original),
                new BakedModelMyriadSpawnEgg(original, original),
                new BakedModelCosmic(original, List.of()));

        Map<String, Object> evidence = new LinkedHashMap<>();
        List<String> checkedModels = new ArrayList<>();
        report.put("clientItemTransformEvidence", evidence);
        evidence.put("models", checkedModels);
        evidence.put("displayContextCount", ItemDisplayContext.values().length);
        evidence.put("leftFlipCasesPerContext", 2);
        float maximumDifference = 0.0F;
        for (WrappedItemModel model : models) {
            String modelName = model.getClass().getSimpleName();
            checkedModels.add(modelName);
            check(model.getTransforms() == transforms,
                    modelName + " did not delegate the original ItemTransforms instance");
            for (ItemDisplayContext context : ItemDisplayContext.values()) {
                for (boolean leftFlip : new boolean[] {false, true}) {
                    evidence.put("lastModel", modelName);
                    evidence.put("lastContext", context.name());
                    evidence.put("lastLeftFlip", leftFlip);
                    PoseStack expected = displayPose();
                    PoseStack actual = displayPose();
                    transforms.getTransform(context).apply(leftFlip, expected);
                    BakedModel applied = model.applyTransform(context, actual, leftFlip);
                    check(applied == model,
                            modelName + " replaced the wrapped model for " + context + " leftFlip=" + leftFlip);
                    float poseDifference = maximumDifference(
                            expected.last().pose().get(new float[16]), actual.last().pose().get(new float[16]));
                    float normalDifference = maximumDifference(
                            expected.last().normal().get(new float[9]), actual.last().normal().get(new float[9]));
                    maximumDifference = Math.max(maximumDifference, Math.max(poseDifference, normalDifference));
                    check(poseDifference <= 0.000001F,
                            modelName + " pose transform mismatch for " + context + " leftFlip=" + leftFlip);
                    check(normalDifference <= 0.000001F,
                            modelName + " normal transform mismatch for " + context + " leftFlip=" + leftFlip);
                }
            }
        }
        evidence.put("passed", true);
        evidence.put("models", checkedModels);
        evidence.put("displayContextCount", ItemDisplayContext.values().length);
        evidence.put("leftFlipCasesPerContext", 2);
        evidence.put("maximumMatrixDifference", maximumDifference);
    }

    private ItemTransform transform(Vector3f rotation, Vector3f translation,
            Vector3f scale, Vector3f rightRotation) {
        return new ItemTransform(rotation, translation, scale, rightRotation);
    }

    private BakedModel transformedModel(ItemTransforms transforms) {
        return (BakedModel) Proxy.newProxyInstance(BakedModel.class.getClassLoader(),
                new Class<?>[] {BakedModel.class}, (proxy, method, arguments) -> {
                    if ("getTransforms".equals(method.getName())) {
                        return transforms;
                    }
                    if ("getOverrides".equals(method.getName())) {
                        return ItemOverrides.EMPTY;
                    }
                    if ("toString".equals(method.getName())) {
                        return "ItemTransformProbeModel";
                    }
                    if ("hashCode".equals(method.getName())) {
                        return System.identityHashCode(proxy);
                    }
                    if ("equals".equals(method.getName())) {
                        return proxy == arguments[0];
                    }
                    throw new UnsupportedOperationException("Unexpected BakedModel probe call: " + method);
                });
    }

    private PoseStack displayPose() {
        PoseStack poseStack = new PoseStack();
        poseStack.translate(2.0F, -3.0F, 0.5F);
        poseStack.mulPose(Axis.XP.rotationDegrees(19.0F));
        poseStack.scale(1.2F, 0.8F, 0.6F);
        return poseStack;
    }

    private float maximumDifference(float[] expected, float[] actual) {
        float difference = 0.0F;
        for (int index = 0; index < expected.length; index++) {
            difference = Math.max(difference, Math.abs(expected[index] - actual[index]));
        }
        return difference;
    }

    private static final class TransformProbeModel extends WrappedItemModel {
        private TransformProbeModel(BakedModel wrapped) {
            super(wrapped);
        }

        @Override
        public void renderItem(ItemStack stack, ItemDisplayContext context,
                PoseStack poseStack, MultiBufferSource buffers,
                int packedLight, int packedOverlay) {
            throw new UnsupportedOperationException("Transform probe must not render");
        }
    }

    private ClassNode readClass(InputStream stream) throws Exception {
        try (stream) {
            ClassNode node = new ClassNode();
            new ClassReader(stream).accept(node, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            return node;
        }
    }

    private MethodNode method(ClassNode owner, String name) {
        return owner.methods.stream().filter(candidate -> name.equals(candidate.name))
                .findFirst().orElse(null);
    }

    private void fail(String reason) {
        if (finished) {
            return;
        }
        report.put("passed", false);
        report.put("failure", reason);
        finish(Minecraft.getInstance(), 1);
    }

    private void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private void finish(Minecraft minecraft, int exitCode) {
        if (finished) {
            return;
        }
        finished = true;
        filters.close();
        Path output = minecraft.gameDirectory.toPath().resolve("port-client-smoke-result.json");
        report.put("exitCode", exitCode);
        report.put("resultPath", output.toString());
        try {
            Files.writeString(output,
                    new GsonBuilder().setPrettyPrinting().create().toJson(report));
            System.out.println("PBG_PORT_CLIENT_SMOKE_RESULT " + output);
        } catch (Exception writeFailure) {
            System.err.println("PBG_PORT_CLIENT_SMOKE_RESULT_WRITE_FAILED " + writeFailure);
            writeFailure.printStackTrace();
            exitCode = 1;
        }

        if (exitCode == 0) {
            System.out.println("PBG_PORT_CLIENT_SMOKE_PASSED " + report);
            minecraft.stop();
        } else {
            System.err.println("PBG_PORT_CLIENT_SMOKE_FAILED " + report);
            Runtime.getRuntime().halt(1);
        }
    }
}
