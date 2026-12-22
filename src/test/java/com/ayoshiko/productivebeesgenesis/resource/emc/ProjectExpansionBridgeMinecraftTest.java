package com.ayoshiko.productivebeesgenesis.resource.emc;

import com.ayoshiko.productivebeesgenesis.resource.ResourceScalarOutput;
import moze_intel.projecte.api.capabilities.block_entity.IEmcStorage;
import net.neoforged.fml.ModList;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.lang.reflect.Proxy;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.Mockito.*;

/** Run twice with -PminecraftTests -PprojectExpansionCompatJar=<real 2.x or 1.x NeoForge JAR>. */
@Tag("minecraft")
class ProjectExpansionBridgeMinecraftTest {
    @Test void installedReleaseExposesExactEmcThroughBothDirections() throws Exception {
        assumeTrue(Boolean.getBoolean("productivebeesgenesis.test.projectExpansion"));
        assertTrue(ModList.get().isLoaded("projectexpansion"));
        Fixture.check();
    }

    private static final class Fixture {
        static void check() throws Exception {
            var amount = BigInteger.ONE.shiftLeft(85).add(BigInteger.valueOf(37));
            var type = ProjectExpansionClasses.find("util.IEmcStorageBigInteger");
            var storage = mock(ResourceScalarOutput.class);
            when(storage.storedExact()).thenReturn(amount);
            when(storage.extractExact(amount, true)).thenReturn(amount);
            var output = new ResourceEmcOutput(null, storage).capability();
            assertTrue(type.isInstance(output), "Must expose the installed mod's exact capability, not just ProjectE long");
            assertEquals(amount, type.getMethod("getStoredEmcBigInteger").invoke(output));
            var simulate = IEmcStorage.EmcAction.SIMULATE;
            assertEquals(amount, type.getMethod("extractEmcBigInteger", BigInteger.class, IEmcStorage.EmcAction.class)
                    .invoke(output, amount, simulate));
            verify(storage).extractExact(amount, true);
            assertEquals(BigInteger.ZERO, ResourceEmcBigIntegerBridge.insert(output, amount, simulate));

            var accepted = amount.subtract(BigInteger.ONE);
            var receiver = (IEmcStorage) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                    (proxy, method, args) -> {
                        assertEquals("insertEmcBigInteger", method.getName());
                        assertEquals(amount, args[0]);
                        assertSame(IEmcStorage.EmcAction.EXECUTE, args[1]);
                        return accepted;
                    });
            assertTrue(ResourceEmcBigIntegerBridge.accepts(receiver));
            assertEquals(accepted, ResourceEmcBigIntegerBridge.insert(receiver, amount, IEmcStorage.EmcAction.EXECUTE));
            assertEquals(String.class, ProjectExpansionClasses.find("util.EMCFormat")
                    .getMethod("formatForceShort", BigInteger.class).getReturnType());
        }
    }
}
