package dev.extraction;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * One quest from quests.json. Types:
 * <ul>
 * <li>kill_player - eliminate {@code count} other players</li>
 * <li>kill_mob - kill {@code count} mobs (optionally only of the type {@code entity}, e.g. "minecraft:zombie")</li>
 * <li>have_item - carry {@code count} of {@code item}; with {@code consume} the items are handed over (taken) on completion</li>
 * <li>visit_zone - enter the quest zone named {@code zone} (made with /extract zone create &lt;name&gt; quest)</li>
 * <li>survive - stay in the raid for {@code minutes} minutes</li>
 * </ul>
 */
public final class Quest {
	public static final List<String> TYPES = List.of("kill_player", "kill_mob", "have_item", "visit_zone", "survive");

	public String id = "";
	public String type = "";
	public int count = 1;
	public String entity = "";
	public String item = "";
	public boolean consume = false;
	/** optional quests are not needed for the evacuation (they only give rewards) */
	public boolean optional = false;
	public String zone = "";
	public int minutes = 1;
	/** language code (en/ru/de/uk) -> title */
	public Map<String, String> title = new HashMap<>();
	public List<Reward> rewards = new ArrayList<>();

	public static final class Reward {
		public String item = "";
		public int count = 1;
	}

	public String type() {
		return type == null ? "" : type.trim().toLowerCase(Locale.ROOT);
	}

	public String itemId() {
		return Cfg.normalizeId(item);
	}

	public String entityId() {
		return Cfg.normalizeId(entity);
	}

	public String zoneName() {
		return zone == null ? "" : zone;
	}

	/** How much progress completes the quest. */
	public int required() {
		String t = type();
		return t.equals("kill_player") || t.equals("kill_mob") || t.equals("have_item") ? Math.max(1, count) : 1;
	}

	public String title(String lang) {
		if (title == null || title.isEmpty()) return id;
		String t = title.get(lang);
		if (t == null) t = title.get("en");
		if (t == null) t = title.values().iterator().next();
		return t == null ? id : t;
	}
}
