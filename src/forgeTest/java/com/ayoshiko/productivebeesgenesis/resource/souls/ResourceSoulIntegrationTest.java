package com.ayoshiko.productivebeesgenesis.resource.souls;

import com.ayoshiko.productivebeesgenesis.resource.ResourceNativeType;
import com.ayoshiko.productivebeesgenesis.resource.ResourceSideConfig;
import com.ayoshiko.productivebeesgenesis.resource.ResourceTypes;
import org.junit.jupiter.api.Test;

import static com.ayoshiko.productivebeesgenesis.resource.souls.ResourceSoulIntegration.accepted;
import static org.junit.jupiter.api.Assertions.*;

class ResourceSoulIntegrationTest {
    @Test void limitsEachDeliveryByCurrentCapacityAndTheOffer() {
        assertEquals(7, accepted(120, 1350, 7));
        assertEquals(1230, accepted(120, 1350, Long.MAX_VALUE));
        assertEquals(Integer.MAX_VALUE, accepted(0, Integer.MAX_VALUE, Long.MAX_VALUE));
        assertEquals(1, accepted(Integer.MAX_VALUE - 1, Integer.MAX_VALUE, Long.MAX_VALUE));
        int simulated = accepted(120, 1350, 2000);
        assertEquals(2, accepted(1348, 1350, simulated));
        assertEquals(0, accepted(120, 100, simulated));
    }

    @Test void invalidOrFullStorageCannotReceive() {
        assertEquals(0, accepted(5, 5, 1));
        assertEquals(0, accepted(0, -1, 1));
        assertEquals(0, accepted(-1, Integer.MAX_VALUE, Long.MAX_VALUE));
        assertEquals(0, accepted(0, Integer.MAX_VALUE, Long.MIN_VALUE));
        assertEquals(0, accepted(0, 1, 0));
    }

    @Test void unavailableExperiencePreservesSavedSideSlotsIncludingBothNeighbors() {
        assertTrue(ResourceTypes.declared(ResourceTypes.EXPERIENCE));
        assertSame(ResourceNativeType.EXPERIENCE, ResourceNativeType.of(ResourceTypes.EXPERIENCE));
        assertFalse(ResourceTypes.available(ResourceTypes.EXPERIENCE));
        assertFalse(ResourceNativeType.EXPERIENCE.available());
        var config = new ResourceSideConfig();
        config.set(ResourceNativeType.SOUL, 13, true);
        config.set(ResourceNativeType.AIR, 27, false);
        config.set(ResourceNativeType.EXPERIENCE, 11, true);
        config.set(ResourceNativeType.LIGHTNING, 53, false);
        var saved = config.save();
        assertArrayEquals(new int[]{63, 0, 63, 13, 27, 11, 53}, saved.getIntArray("outputs"));
        var restored = ResourceSideConfig.load(saved);
        assertEquals(saved, restored.save());
        assertTrue(restored.eject(ResourceNativeType.EXPERIENCE));
        assertFalse(restored.eject(ResourceNativeType.LIGHTNING));
    }
}
