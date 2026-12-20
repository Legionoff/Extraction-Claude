package dev.extraction;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.Container;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;

/**
 * config/extraction_raid/loot.json
 * <ul>
 * <li>categories: category name -> items (a plain item id, or {"item": id, "weight": n, "min": n, "max": n})</li>
 * <li>profiles: profile name -> how many item rolls a container gets and the weight of each category.
 * A container is bound to a profile; rare categories can still appear in a "common" profile, just with a tiny weight.</li>
 * </ul>
 */
public final class LootConfig {
	public Map<String, List<JsonElement>> categories = new LinkedHashMap<>();
	public Map<String, Profile> profiles = new LinkedHashMap<>();

	public static final class Profile {
		/** {min, max} number of item rolls per container */
		public int[] rolls = {2, 5};
		/** category -> weight */
		public Map<String, Integer> weights = new LinkedHashMap<>();
	}

	private record Entry(Item item, int weight, int min, int max) {}

	private transient Map<String, List<Entry>> parsed = new HashMap<>();
	/** Problems found while loading (unknown items, unknown categories); shown by /extract check. */
	public transient List<String> problems = new ArrayList<>();

	public static LootConfig load() {
		Path f = Cfg.dir().resolve("loot.json");
		Cfg.ensureDefault(f, "loot.json");
		LootConfig c = Cfg.read(f, LootConfig.class);
		if (c == null) c = new LootConfig();
		if (c.categories == null) c.categories = new LinkedHashMap<>();
		if (c.profiles == null) c.profiles = new LinkedHashMap<>();
		c.parse();
		return c;
	}

	static Item findItem(String id) {
		Identifier key = Identifier.tryParse(Cfg.normalizeId(id));
		if (key == null) return null;
		Optional<Item> it = BuiltInRegistries.ITEM.getOptional(key);
		if (it.isEmpty() || it.get() == Items.AIR) return null;
		return it.get();
	}

	/** @return true if this item id exists */
	public static boolean itemExists(String id) {
		return findItem(id) != null;
	}

	private void parse() {
		parsed = new HashMap<>();
		problems = new ArrayList<>();
		for (Map.Entry<String, List<JsonElement>> cat : categories.entrySet()) {
			List<Entry> list = new ArrayList<>();
			if (cat.getValue() != null) {
				for (JsonElement el : cat.getValue()) {
					try {
						String id;
						int weight = 1, min = 1, max = 1;
						if (el.isJsonPrimitive()) {
							id = el.getAsString();
						} else {
							JsonObject o = el.getAsJsonObject();
							id = o.get("item").getAsString();
							if (o.has("weight")) weight = o.get("weight").getAsInt();
							if (o.has("min")) min = o.get("min").getAsInt();
							max = o.has("max") ? o.get("max").getAsInt() : min;
						}
						Item item = findItem(id);
						if (item == null) {
							problems.add(cat.getKey() + ": " + id);
							ExtractionMod.LOGGER.warn("loot.json: unknown item {} in category {}", id, cat.getKey());
							continue;
						}
						min = Math.max(1, min);
						list.add(new Entry(item, Math.max(1, weight), min, Math.max(min, max)));
					} catch (Exception e) {
						problems.add(cat.getKey() + ": " + el);
						ExtractionMod.LOGGER.warn("loot.json: bad entry {} in category {}", el, cat.getKey());
					}
				}
			}
			parsed.put(cat.getKey(), list);
		}
		for (Map.Entry<String, Profile> p : profiles.entrySet()) {
			if (p.getValue() == null || p.getValue().weights == null) continue;
			for (String cat : p.getValue().weights.keySet()) {
				if (!categories.containsKey(cat)) problems.add("profile " + p.getKey() + ": category " + cat);
			}
		}
	}

	public boolean hasProfile(String name) {
		return profiles.containsKey(name);
	}

	/** Clears the container and fills it by the profile (an unknown profile falls back to "default"). */
	public void fill(Container c, String profileName) {
		Profile pr = profiles.get(profileName);
		if (pr == null) pr = profiles.get("default");
		if (pr == null || pr.weights == null) return;
		c.clearContent();
		ThreadLocalRandom r = ThreadLocalRandom.current();
		int lo = pr.rolls != null && pr.rolls.length > 0 ? Math.max(0, pr.rolls[0]) : 1;
		int hi = pr.rolls != null && pr.rolls.length > 1 ? pr.rolls[1] : lo;
		if (hi < lo) hi = lo;
		int n = lo + r.nextInt(hi - lo + 1);
		List<Integer> free = new ArrayList<>();
		for (int i = 0; i < c.getContainerSize(); i++) free.add(i);
		for (int i = 0; i < n && !free.isEmpty(); i++) {
			Entry e = pick(pr, r);
			if (e == null) continue;
			int count = e.min() + (e.max() > e.min() ? r.nextInt(e.max() - e.min() + 1) : 0);
			ItemStack s = new ItemStack(e.item(), 1);
			s.setCount(Math.max(1, Math.min(count, s.getMaxStackSize())));
			int slot = free.remove(r.nextInt(free.size()));
			c.setItem(slot, s);
		}
	}

	private Entry pick(Profile pr, ThreadLocalRandom r) {
		int total = 0;
		for (Map.Entry<String, Integer> w : pr.weights.entrySet()) {
			if (w.getValue() != null && w.getValue() > 0 && !entries(w.getKey()).isEmpty()) total += w.getValue();
		}
		if (total <= 0) return null;
		int roll = r.nextInt(total);
		for (Map.Entry<String, Integer> w : pr.weights.entrySet()) {
			if (w.getValue() == null || w.getValue() <= 0 || entries(w.getKey()).isEmpty()) continue;
			roll -= w.getValue();
			if (roll < 0) return pickEntry(entries(w.getKey()), r);
		}
		return null;
	}

	private List<Entry> entries(String category) {
		List<Entry> l = parsed.get(category);
		return l == null ? List.of() : l;
	}

	private static Entry pickEntry(List<Entry> list, ThreadLocalRandom r) {
		int total = 0;
		for (Entry e : list) total += e.weight();
		int roll = r.nextInt(total);
		for (Entry e : list) {
			roll -= e.weight();
			if (roll < 0) return e;
		}
		return list.get(list.size() - 1);
	}
}
