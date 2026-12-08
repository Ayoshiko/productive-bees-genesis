package com.ayoshiko.portClientSmoke;

import com.google.gson.GsonBuilder;
import com.ayoshiko.productivebeesgenesis.client.render.cosmic.CosmicShaders;
import net.minecraft.SharedConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.AccessibilityOnboardingScreen;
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

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 检查 Forge 1.20.1 Issue #16 依赖组合的隔离客户端探针。 */
@Mod("genesis_port_client_smoke")
public final class PortClientSmoke {
    private static final int MAX_WAIT_TICKS = 20 * 60;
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
    private static volatile boolean firstClientResourceReloadCompleted;

    public PortClientSmoke() {
        report.put("minecraftExpected", "1.20.1");
        report.put("forgeExpected", "47.4.20");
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
                Map<String, Object> shaders = shaderEvidence();
                report.put("shaderEvidence", shaders);
                if (allShadersReady(shaders)) {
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
        check("47.4.20".equals(report.get("forgeActual")),
                "Unexpected Forge version " + report.get("forgeActual"));

        Map<String, Object> dependencies = dependencies();
        report.put("dependencies", dependencies);
        expectVersion(dependencies, "productivebees", "1.20.1-12.6.0");
        expectVersion(dependencies, "useless_mod", "20.2.5.6");
        expectVersion(dependencies, "ae2", "15.4.10");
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
