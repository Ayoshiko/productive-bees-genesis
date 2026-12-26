package com.ayoshiko.productivebeesgenesis.config;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

class ModMetadataTest {

	@Test
	void forgeModListUsesEnglishSearchableDisplayName() throws IOException {
		String metadata = Files.readString(Path.of("src/main/resources/META-INF/mods.toml"));

		assertTrue(metadata.contains("modId=\"productivebeesgenesis\""));
		assertTrue(metadata.contains("displayName=\"Productive Bees: Genesis\""));
	}
}
