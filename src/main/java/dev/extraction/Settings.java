package dev.extraction;

import java.nio.file.Path;

/** config/extraction_raid/settings.json */
public final class Settings {
	/** Raid length in minutes (0 = no limit). When it runs out, everybody still in the raid is Missing In Action. */
	public int raidMinutes = 30;
	/** How long a player must stand inside an evacuation zone. */
	public int evacSeconds = 10;
	/** How many quests from the pool (quests.json) every player gets at random each raid; 0 or >= pool size = all of them. */
	public int questsPerPlayer = 0;
	/** What happens to players still in the raid when the time runs out: "kill" (they die, losing their gear) or "lobby" (sent to the lobby with their gear). */
	public String mia = "kill";

	public static Settings load() {
		Path f = Cfg.dir().resolve("settings.json");
		Settings s = Cfg.read(f, Settings.class);
		if (s == null) {
			s = new Settings();
			Cfg.write(f, s);
		}
		if (s.mia == null) s.mia = "kill";
		return s;
	}

	public void save() {
		Cfg.write(Cfg.dir().resolve("settings.json"), this);
	}
}
