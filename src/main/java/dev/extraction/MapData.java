package dev.extraction;

import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Everything that belongs to the map: lobby, spawn points, loot containers, evacuation / quest zones.
 * Stored inside the world folder (extraction_map.json), so copying the world to a server brings it along.
 */
public final class MapData {
	public String lobbyDim;
	/** x, y, z, yaw */
	public double[] lobby;
	public List<Spawn> spawns = new ArrayList<>();
	public List<ContainerRec> containers = new ArrayList<>();
	public List<Zone> zones = new ArrayList<>();

	public static final class Spawn {
		public String dim;
		public double x, y, z;
		public float yaw;
	}

	public static final class ContainerRec {
		public String dim;
		public int x, y, z;
		public String profile = "default";
	}

	public static final class Zone {
		public String name;
		/** "evac" or "quest" */
		public String kind = "evac";
		public String dim;
		public int[] p1;
		public int[] p2;

		public Zone() {}

		public Zone(String name, String kind) {
			this.name = name;
			this.kind = kind;
		}

		public boolean isEvac() {
			return "evac".equals(kind);
		}

		public boolean complete() {
			return p1 != null && p2 != null && dim != null;
		}

		public double minX() { return Math.min(p1[0], p2[0]); }
		public double minY() { return Math.min(p1[1], p2[1]); }
		public double minZ() { return Math.min(p1[2], p2[2]); }
		public double maxX() { return Math.max(p1[0], p2[0]) + 1; }
		public double maxY() { return Math.max(p1[1], p2[1]) + 1; }
		public double maxZ() { return Math.max(p1[2], p2[2]) + 1; }

		public boolean contains(String dimension, double x, double y, double z) {
			if (!complete() || !dim.equals(dimension)) return false;
			return x >= minX() && x < maxX() && y >= minY() && y < maxY() && z >= minZ() && z < maxZ();
		}
	}

	private static Path file(MinecraftServer s) {
		return s.getWorldPath(LevelResource.ROOT).resolve("extraction_map.json");
	}

	public static MapData load(MinecraftServer s) {
		MapData d = Cfg.read(file(s), MapData.class);
		if (d == null) d = new MapData();
		if (d.spawns == null) d.spawns = new ArrayList<>();
		if (d.containers == null) d.containers = new ArrayList<>();
		if (d.zones == null) d.zones = new ArrayList<>();
		return d;
	}

	public void save(MinecraftServer s) {
		Cfg.write(file(s), this);
	}

	public Zone zone(String name, String kind) {
		for (Zone z : zones) {
			if (z.name.equalsIgnoreCase(name) && (kind == null || kind.equals(z.kind))) return z;
		}
		return null;
	}

	public List<Zone> evacZones() {
		List<Zone> l = new ArrayList<>();
		for (Zone z : zones) if (z.isEvac()) l.add(z);
		return l;
	}

	public ContainerRec containerAt(String dim, int x, int y, int z) {
		for (ContainerRec c : containers) {
			if (c.x == x && c.y == y && c.z == z && dim.equals(c.dim)) return c;
		}
		return null;
	}
}
