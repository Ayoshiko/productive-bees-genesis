package com.ayoshiko.productivebeesgenesis.config;

import com.electronwill.nightconfig.core.file.CommentedFileConfig;
import com.electronwill.nightconfig.core.io.ParsingException;
import net.minecraftforge.common.ForgeConfigSpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClientConfigBatchTest {
    @TempDir Path dir;

    @Test
    void firstLoadKeepsWindowFieldsEvenWhenForgeCorrectsOldNamesBeforeLoadingEvent() throws Exception {
        var pair = new ForgeConfigSpec.Builder().configure(ClientConfig::new);
        var path = dir.resolve("client.toml");
        String original = """
                [window_positions.ae_input]
                x = 4
                y = -9
                pinned = true
                [window_positions.window_ae_input]
                x = 15
                """;
        Files.writeString(path, original);
        ClientConfigMigrationService.captureBeforeCorrection(path);
        assertEquals(original, Files.readString(path));
        try (var file = CommentedFileConfig.builder(path).sync().preserveInsertionOrder().autosave().build()) {
            file.load();
            pair.getValue().setConfig(file);
            var corrected = ClientConfigMigrationService.parse(path);
            assertFalse(corrected.contains("window_positions.ae_input.x"));
            var saved = ClientConfigMigrationService.legacySource(path);
            assertNotNull(saved);
            assertNull(ClientConfigMigrationService.legacySource(path));
            var migrated = ClientConfigMigrationService.migrateWindowPositions(saved, corrected);
            assertEquals(2, migrated.copiedValues());
            ClientConfigMigrationService.writeAtomically(path, corrected);
            file.load();
            pair.getValue().afterReload();
            var ae = pair.getKey().windowPositions.getEntry("window_ae_input");
            assertEquals(15, ae.x.get());
            assertEquals(-9, ae.y.get());
            assertTrue(ae.pinned.get());
        }
    }

    @Test
    void rapidWindowAndEditorUpdatesSurviveReloadWithOtherSectionsAndLegacyValuesIntact() throws Exception {
        var pair = new ForgeConfigSpec.Builder().configure(ClientConfig::new);
        var client = pair.getKey();
        var spec = pair.getValue();
        var ae = client.windowPositions.getEntry("window_ae_input");
        var feeder = client.windowPositions.getEntry("window_feeder");
        var path = dir.resolve("client.toml");
        try (var file = CommentedFileConfig.builder(path).sync().preserveInsertionOrder().autosave().build()) {
            spec.setConfig(file);
            file.set("window_positions.ae_input.x", -98);
            var before = ClientConfigMigrationService.parse(path);
            // An editor has changed an unrelated field before Forge's watcher has caught up.
            before.set(client.particleCount.getPath(), 17);
            ClientConfigMigrationService.writeAtomically(path, before);
            for (int i = 1; i <= 16; i++) {
                boolean pinned = (i & 1) == 1;
                assertTrue(ClientConfig.update(spec, file, Map.of(ae.pinned, pinned)));
                assertTrue(ClientConfig.update(spec, file, Map.of(ae.x, i, ae.y, -i)));
                assertTrue(ClientConfig.update(spec, file, Map.of(client.showPortColors, !pinned,
                        client.portColorRenderRange, 4 + i)));
                assertEquals(i, ae.x.get());
                assertEquals(-i, ae.y.get());
                assertEquals(pinned, ae.pinned.get());
                file.load();
                spec.afterReload();
                assertEquals(i, ae.x.get());
                assertEquals(-i, ae.y.get());
                assertEquals(pinned, ae.pinned.get());
                assertEquals(!pinned, client.showPortColors.get());
                assertEquals(4 + i, client.portColorRenderRange.get());
                assertEquals(Integer.MAX_VALUE, feeder.x.get());
                assertEquals(17, client.particleCount.get());
                assertFalse(feeder.pinned.get());
                assertEquals(Integer.valueOf(-98), file.get("window_positions.ae_input.x"));
                assertEquals(before.getComment("mek_port_visualization"), file.getComment("mek_port_visualization"));
                assertEquals(before.valueMap().keySet().stream().toList(), file.valueMap().keySet().stream().toList());
            }
            try (var siblings = Files.list(dir)) {
                assertEquals(java.util.List.of(path), siblings.toList());
            }
        }
    }

    @Test
    void invalidFieldsOrUnreadableTomlLeaveBothMemoryAndDiskUnchanged() throws Exception {
        var pair = new ForgeConfigSpec.Builder().configure(ClientConfig::new);
        var client = pair.getKey();
        var spec = pair.getValue();
        var path = dir.resolve("client.toml");
        try (var file = CommentedFileConfig.builder(path).sync().preserveInsertionOrder().autosave().build()) {
            spec.setConfig(file);
            String original = Files.readString(path);
            assertFalse(ClientConfig.update(spec, file, Map.of(client.showPortColors, false, client.portColorRenderRange, 33)));
            assertEquals(original, Files.readString(path));
            assertTrue(client.showPortColors.get());
            assertEquals(16, client.portColorRenderRange.get());
            String partial = "[mek_port_visualization]\nshowPortColors = true\n";
            Files.writeString(path, partial);
            assertFalse(ClientConfig.update(spec, file, Map.of(client.showPortColors, false)));
            assertEquals(partial, Files.readString(path));
            String broken = "[unfinished";
            Files.writeString(path, broken);
            assertThrows(ParsingException.class,
                    () -> ClientConfig.update(spec, file, Map.of(client.showPortColors, false)));
            assertTrue(client.showPortColors.get());
            assertEquals(broken, Files.readString(path));
        }
    }
}
