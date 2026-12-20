package dev.extraction;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** config/extraction_raid/quests.json */
public final class QuestConfig {
	public List<Quest> quests = new ArrayList<>();

	public static QuestConfig load() {
		Path f = Cfg.dir().resolve("quests.json");
		Cfg.ensureDefault(f, "quests.json");
		QuestConfig c = Cfg.read(f, QuestConfig.class);
		if (c == null) c = new QuestConfig();
		if (c.quests == null) c.quests = new ArrayList<>();
		c.quests.removeIf(q -> q == null || q.id == null || q.id.isBlank());
		for (Quest q : c.quests) {
			if (q.title == null) q.title = new java.util.HashMap<>();
			if (q.rewards == null) q.rewards = new ArrayList<>();
		}
		return c;
	}

	public void save() {
		Cfg.write(Cfg.dir().resolve("quests.json"), this);
	}

	public Quest find(String id) {
		for (Quest q : quests) if (q.id.equalsIgnoreCase(id)) return q;
		return null;
	}
}
