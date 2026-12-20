package dev.extraction;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** Small JSON helpers for the config folder (config/extraction_raid/) and the world folder. */
final class Cfg {
	static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

	private Cfg() {}

	static Path dir() {
		return FabricLoader.getInstance().getConfigDir().resolve("extraction_raid");
	}

	/** @return the parsed file, or null if it is missing or broken (the error is logged) */
	static <T> T read(Path file, Class<T> type) {
		try {
			if (Files.exists(file)) return GSON.fromJson(Files.readString(file, StandardCharsets.UTF_8), type);
		} catch (Exception e) {
			ExtractionMod.LOGGER.error("Could not read {}", file, e);
		}
		return null;
	}

	static void write(Path file, Object value) {
		try {
			if (file.getParent() != null) Files.createDirectories(file.getParent());
			Files.writeString(file, GSON.toJson(value), StandardCharsets.UTF_8);
		} catch (IOException e) {
			ExtractionMod.LOGGER.error("Could not write {}", file, e);
		}
	}

	/** Copies the default file from the jar into the config folder if the user does not have one yet. */
	static void ensureDefault(Path file, String resourceName) {
		if (Files.exists(file)) return;
		try (InputStream in = Cfg.class.getResourceAsStream("/assets/extraction_raid/defaults/" + resourceName)) {
			if (in == null) return;
			Files.createDirectories(file.getParent());
			Files.copy(in, file);
		} catch (IOException e) {
			ExtractionMod.LOGGER.error("Could not create default {}", file, e);
		}
	}

	/** "iron_ingot" -> "minecraft:iron_ingot"; blank stays blank. */
	static String normalizeId(String id) {
		if (id == null) return "";
		String s = id.trim().toLowerCase();
		if (s.isEmpty()) return "";
		return s.contains(":") ? s : "minecraft:" + s;
	}
}
