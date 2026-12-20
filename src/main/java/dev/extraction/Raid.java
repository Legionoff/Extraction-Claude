package dev.extraction;

import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSetActionBarTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitlesAnimationPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * The extraction raid: players are dropped on the map, fight, loot containers and finish quests;
 * once the quests are done an evacuation zone opens for them. Whoever evacuates keeps everything they carry.
 */
public final class Raid {
	public static final Raid INSTANCE = new Raid();

	public enum Phase { STOPPED, RUNNING }

	public enum State { ALIVE, EVACUATED, DEAD }

	public MinecraftServer server;
	public Settings settings = new Settings();
	public LootConfig loot = new LootConfig();
	public QuestConfig quests = new QuestConfig();
	public MapData map = new MapData();

	public Phase phase = Phase.STOPPED;
	/** true: vanilla scoreboard teams play together (/team ...); false: free for all */
	public boolean teams;
	public long ticks;

	/** How many containers the last raid start filled / could not fill (shown to the admin). */
	public int lastFilled;
	public int lastMissing;

	private final Map<UUID, State> players = new LinkedHashMap<>();
	private final Map<UUID, Map<String, Integer>> progress = new HashMap<>();
	private final Map<UUID, Set<String>> completed = new HashMap<>();
	/** player -> ids of the quests drawn for them from the pool at the raid start */
	private final Map<UUID, List<String>> assigned = new HashMap<>();
	private final Map<UUID, Integer> evacTicks = new HashMap<>();
	/** players who died / are missing: sent to the lobby as soon as they respawn */
	private final Set<UUID> toLobby = new HashSet<>();

	private Raid() {}

	// ------------------------------------------------------------------ lifecycle

	public void onStart(MinecraftServer s) {
		this.server = s;
		reload();
		this.map = MapData.load(s);
	}

	public void onStop() {
		if (server != null) saveMap();
		phase = Phase.STOPPED;
	}

	public void reload() {
		settings = Settings.load();
		loot = LootConfig.load();
		quests = QuestConfig.load();
	}

	public void saveMap() {
		if (server != null) map.save(server);
	}

	// ------------------------------------------------------------------ containers

	/** Registers every container block within the cube of the given radius around {@code center}. @return how many were registered */
	public int registerArea(ServerLevel level, BlockPos center, int radius, String profile) {
		String dim = level.dimension().toString();
		int n = 0;
		for (int x = center.getX() - radius; x <= center.getX() + radius; x++) {
			for (int y = center.getY() - radius; y <= center.getY() + radius; y++) {
				for (int z = center.getZ() - radius; z <= center.getZ() + radius; z++) {
					BlockPos p = new BlockPos(x, y, z);
					if (!(level.getBlockEntity(p) instanceof Container)) continue;
					MapData.ContainerRec old = map.containerAt(dim, x, y, z);
					if (old != null) map.containers.remove(old);
					MapData.ContainerRec rec = new MapData.ContainerRec();
					rec.dim = dim;
					rec.x = x;
					rec.y = y;
					rec.z = z;
					rec.profile = profile;
					map.containers.add(rec);
					n++;
				}
			}
		}
		saveMap();
		return n;
	}

	/** Unregisters the containers within the cube of the given radius. @return how many were removed */
	public int unregisterArea(String dim, BlockPos center, int radius) {
		int before = map.containers.size();
		map.containers.removeIf(c -> dim.equals(c.dim)
				&& Math.abs(c.x - center.getX()) <= radius && Math.abs(c.y - center.getY()) <= radius && Math.abs(c.z - center.getZ()) <= radius);
		saveMap();
		return before - map.containers.size();
	}

	// ------------------------------------------------------------------ helpers

	private static String[] err(String key) {
		return new String[]{key, ""};
	}

	public void run(String command) {
		server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSuppressedOutput(), command);
	}

	/** "ResourceKey[minecraft:dimension / minecraft:overworld]" -> "minecraft:overworld" */
	static String dimId(String key) {
		int i = key.lastIndexOf("/ ");
		int j = key.lastIndexOf(']');
		if (i >= 0 && j > i) return key.substring(i + 2, j).trim();
		return key;
	}

	public void teleport(ServerPlayer p, String dim, double x, double y, double z, float yaw) {
		run(String.format(Locale.ROOT, "execute in %s run tp %s %.3f %.3f %.3f %.1f 0", dimId(dim), p.getUUID(), x, y, z, yaw));
	}

	private void teleportLobby(ServerPlayer p) {
		if (map.lobby == null || map.lobbyDim == null) return;
		teleport(p, map.lobbyDim, map.lobby[0], map.lobby[1], map.lobby[2], (float) map.lobby[3]);
	}

	private ServerLevel findLevel(String dim) {
		for (ServerLevel l : server.getAllLevels()) {
			if (l.dimension().toString().equals(dim)) return l;
		}
		return null;
	}

	private ServerPlayer find(UUID id) {
		return server.getPlayerList().getPlayer(id);
	}

	private void msg(ServerPlayer p, String key, Object... args) {
		p.sendSystemMessage(Lang.comp(Lang.of(p), key, args));
	}

	private void actionbar(ServerPlayer p, String key, Object... args) {
		p.connection.send(new ClientboundSetActionBarTextPacket(Lang.comp(Lang.of(p), key, args)));
	}

	private void title(ServerPlayer p, String titleKey, ChatFormatting color, String subKey, Object... subArgs) {
		String lang = Lang.of(p);
		p.connection.send(new ClientboundSetTitlesAnimationPacket(10, 70, 20));
		p.connection.send(new ClientboundSetSubtitleTextPacket(Lang.comp(lang, subKey, subArgs)));
		p.connection.send(new ClientboundSetTitleTextPacket(Lang.comp(lang, titleKey).withStyle(color, ChatFormatting.BOLD)));
	}

	/** Sends a message to everybody who takes part in the current raid. */
	private void tellParticipants(String key, Object... args) {
		for (UUID id : players.keySet()) {
			ServerPlayer p = find(id);
			if (p != null) msg(p, key, args);
		}
	}

	private static String clock(long seconds) {
		return String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60);
	}

	private static String teamOf(ServerPlayer p) {
		return p.getTeam() == null ? null : p.getTeam().getName();
	}

	private boolean sameTeam(ServerPlayer a, ServerPlayer b) {
		if (!teams) return false;
		String ta = teamOf(a);
		return ta != null && ta.equals(teamOf(b));
	}

	/** Splits all online players (not spectators) at random into n scoreboard teams raid_1..raid_n (friendly fire off). */
	public int autoTeams(int n) {
		if (server == null) return 0;
		n = Math.max(2, Math.min(8, n));
		String[] colors = {"red", "blue", "yellow", "green", "aqua", "light_purple", "gold", "white"};
		for (int i = 1; i <= n; i++) {
			run("team remove raid_" + i);
			run("team add raid_" + i);
			run("team modify raid_" + i + " color " + colors[i - 1]);
			run("team modify raid_" + i + " friendlyFire false");
		}
		List<ServerPlayer> list = new ArrayList<>();
		for (ServerPlayer p : server.getPlayerList().getPlayers()) if (!p.isSpectator()) list.add(p);
		Collections.shuffle(list);
		int i = 0;
		for (ServerPlayer p : list) run("team join raid_" + (i++ % n + 1) + " " + p.getUUID());
		return list.size();
	}

	public int count(State s) {
		int n = 0;
		for (State v : players.values()) if (v == s) n++;
		return n;
	}

	public boolean isParticipant(UUID id) {
		return players.containsKey(id);
	}

	// ------------------------------------------------------------------ quests

	/** The quests this player got from the pool for the current raid. */
	public List<Quest> questsOf(UUID id) {
		List<Quest> l = new ArrayList<>();
		for (String qid : assigned.getOrDefault(id, List.of())) {
			Quest q = quests.find(qid);
			if (q != null) l.add(q);
		}
		return l;
	}

	/** Draws {@code settings.questsPerPlayer} random quests from the pool for every player (different players may get the same ones).
	 *  0, or at least as many as the pool holds, means everybody gets the whole pool. */
	private void assignQuests(List<ServerPlayer> list) {
		assigned.clear();
		int pool = quests.quests.size();
		int n = settings.questsPerPlayer;
		boolean all = n <= 0 || n >= pool;
		for (ServerPlayer p : list) {
			List<Quest> pick = new ArrayList<>(quests.quests);
			if (!all) {
				Collections.shuffle(pick);
				pick = new ArrayList<>(pick.subList(0, n));
				pick.sort(java.util.Comparator.comparingInt(quests.quests::indexOf)); // keep the pool order for display
			}
			List<String> ids = new ArrayList<>();
			for (Quest q : pick) ids.add(q.id);
			assigned.put(p.getUUID(), ids);
		}
	}

	public boolean isDone(UUID id, Quest q) {
		return completed.getOrDefault(id, Set.of()).contains(q.id);
	}

	private int questsRemaining(UUID id) {
		int n = 0;
		for (Quest q : questsOf(id)) if (!q.optional && !isDone(id, q)) n++;
		return n;
	}

	public boolean questsDone(UUID id) {
		return questsRemaining(id) == 0;
	}

	private int doneCount(UUID id) {
		int n = 0;
		for (Quest q : questsOf(id)) if (isDone(id, q)) n++;
		return n;
	}

	private void setProgress(UUID id, Quest q, int value) {
		progress.computeIfAbsent(id, k -> new HashMap<>()).put(q.id, value);
	}

	public int getProgress(UUID id, Quest q) {
		return progress.getOrDefault(id, Map.of()).getOrDefault(q.id, 0);
	}

	private void complete(ServerPlayer p, Quest q) {
		UUID id = p.getUUID();
		if (!completed.computeIfAbsent(id, k -> new HashSet<>()).add(q.id)) return;
		setProgress(id, q, q.required());
		String lang = Lang.of(p);
		msg(p, "quest.done", q.title(lang));
		for (Quest.Reward r : q.rewards) {
			Item item = LootConfig.findItem(r.item);
			if (item == null) continue;
			int given = Math.max(1, Math.min(r.count, 999));
			String name = new ItemStack(item, 1).getHoverName().getString();
			// /give puts the items into the inventory and drops what does not fit
			run("give " + id + " " + Cfg.normalizeId(r.item) + " " + given);
			msg(p, "quest.reward", given, name);
		}
		if (questsDone(id)) {
			msg(p, "quest.allDone");
			title(p, "title.evacOpen", ChatFormatting.GREEN, "title.evacOpen.sub");
		}
	}

	/** Called every second for each living participant: the quest types that are checked by looking at the player. */
	private void evalQuests(ServerPlayer p) {
		UUID id = p.getUUID();
		String dim = p.level().dimension().toString();
		for (Quest q : questsOf(id)) {
			if (isDone(id, q)) continue;
			String t = q.type();
			if (t.equals("have_item")) {
				int have = countItem(p, q.itemId());
				setProgress(id, q, Math.min(have, q.required()));
				if (have >= q.required()) {
					if (q.consume) removeItem(p, q.itemId(), q.required());
					complete(p, q);
				}
			} else if (t.equals("survive")) {
				long need = Math.max(1, q.minutes) * 1200L;
				if (ticks >= need) complete(p, q);
			} else if (t.equals("visit_zone")) {
				MapData.Zone z = map.zone(q.zoneName(), "quest");
				if (z != null && z.contains(dim, p.getX(), p.getY(), p.getZ())) complete(p, q);
			}
		}
	}

	private static String itemId(ItemStack s) {
		return String.valueOf(BuiltInRegistries.ITEM.getKey(s.getItem()));
	}

	private static int countItem(ServerPlayer p, String want) {
		if (want.isEmpty()) return 0;
		Inventory inv = p.getInventory();
		int n = 0;
		for (int i = 0; i < inv.getContainerSize(); i++) {
			ItemStack s = inv.getItem(i);
			if (!s.isEmpty() && itemId(s).equals(want)) n += s.getCount();
		}
		return n;
	}

	private static void removeItem(ServerPlayer p, String want, int amount) {
		Inventory inv = p.getInventory();
		int left = amount;
		for (int i = 0; i < inv.getContainerSize() && left > 0; i++) {
			ItemStack s = inv.getItem(i);
			if (s.isEmpty() || !itemId(s).equals(want)) continue;
			int take = Math.min(left, s.getCount());
			s.shrink(take);
			left -= take;
		}
	}

	/** A kill by a participant: advance every matching kill quest. */
	private void credit(ServerPlayer killer, String type, String entityId) {
		UUID id = killer.getUUID();
		String lang = Lang.of(killer);
		for (Quest q : questsOf(id)) {
			if (isDone(id, q) || !q.type().equals(type)) continue;
			if (type.equals("kill_mob") && !q.entityId().isEmpty() && !q.entityId().equals(entityId)) continue;
			int n = getProgress(id, q) + 1;
			setProgress(id, q, n);
			if (n >= q.required()) complete(killer, q);
			else actionbar(killer, "quest.progress", q.title(lang), n, q.required());
		}
	}

	public List<Component> questLines(ServerPlayer p) {
		String lang = Lang.of(p);
		UUID id = p.getUUID();
		List<Component> out = new ArrayList<>();
		for (Quest q : questsOf(id)) {
			boolean done = isDone(id, q);
			int n = done ? q.required() : getProgress(id, q);
			String tag = !q.optional ? "" : " " + Lang.str(lang, "quest.optionalTag");
			out.add(Lang.comp(lang, done ? "quest.line.done" : "quest.line.open", q.title(lang), n, q.required(), tag));
		}
		return out;
	}

	// ------------------------------------------------------------------ raid control

	/** @return null on success, otherwise {translation key, argument} */
	public String[] start(boolean teamsMode) {
		if (phase == Phase.RUNNING) return err("err.running");
		if (map.lobby == null) return err("err.noLobby");
		if (map.evacZones().isEmpty()) return err("err.noEvac");

		List<ServerPlayer> list = new ArrayList<>();
		for (ServerPlayer p : server.getPlayerList().getPlayers()) {
			if (p.isSpectator() || !p.isAlive()) continue;
			if (teamsMode && teamOf(p) == null) continue;
			list.add(p);
		}
		if (list.isEmpty()) return err("err.noPlayers");
		if (teamsMode) {
			Set<String> distinct = new HashSet<>();
			for (ServerPlayer p : list) distinct.add(teamOf(p));
			if (distinct.size() < 2) return err("err.teams");
		}

		teams = teamsMode;
		ticks = 0;
		players.clear();
		progress.clear();
		completed.clear();
		evacTicks.clear();
		toLobby.clear();
		for (ServerPlayer p : list) players.put(p.getUUID(), State.ALIVE);
		assignQuests(list);

		fillContainers();
		dropOnMap(list);
		phase = Phase.RUNNING;

		for (ServerPlayer p : list) {
			int total = questsOf(p.getUUID()).size();
			title(p, "title.raidStart", ChatFormatting.GOLD, "title.raidStart.sub", total);
			msg(p, "chat.raidStart", settings.raidMinutes <= 0 ? "-" : settings.raidMinutes + " min", total);
		}
		return null;
	}

	/** Admin abort: nobody is punished. */
	public void abort() {
		if (phase != Phase.RUNNING) return;
		phase = Phase.STOPPED;
		tellParticipants("chat.raidAborted");
		evacTicks.clear();
	}

	private void fillContainers() {
		lastFilled = 0;
		lastMissing = 0;
		for (MapData.ContainerRec c : map.containers) {
			ServerLevel level = findLevel(c.dim);
			if (level == null) {
				lastMissing++;
				continue;
			}
			level.getChunk(c.x >> 4, c.z >> 4); // makes sure the chunk is loaded
			BlockEntity be = level.getBlockEntity(new BlockPos(c.x, c.y, c.z));
			if (!(be instanceof Container cont)) {
				lastMissing++;
				continue;
			}
			loot.fill(cont, c.profile);
			be.setChanged();
			lastFilled++;
		}
	}

	private void dropOnMap(List<ServerPlayer> list) {
		if (map.spawns.isEmpty()) return;
		List<MapData.Spawn> sp = new ArrayList<>(map.spawns);
		Collections.shuffle(sp);
		ThreadLocalRandom r = ThreadLocalRandom.current();
		boolean shared = teams || list.size() > sp.size();
		Map<String, MapData.Spawn> byTeam = new HashMap<>();
		int next = 0;
		for (ServerPlayer p : list) {
			MapData.Spawn s;
			if (teams) {
				String t = teamOf(p);
				s = byTeam.get(t);
				if (s == null) {
					s = sp.get(next++ % sp.size());
					byTeam.put(t, s);
				}
			} else {
				s = sp.get(next++ % sp.size());
			}
			double dx = shared ? r.nextDouble(-1.5, 1.5) : 0;
			double dz = shared ? r.nextDouble(-1.5, 1.5) : 0;
			teleport(p, s.dim, s.x + dx, s.y, s.z + dz, s.yaw);
		}
	}

	/** Ends the raid when nobody is left in it. */
	private void checkEnd() {
		if (phase == Phase.RUNNING && count(State.ALIVE) == 0) finish(false);
	}

	/** @param timeout true: the time ran out, whoever is still inside is Missing In Action */
	private void finish(boolean timeout) {
		if (phase != Phase.RUNNING) return;
		phase = Phase.STOPPED;
		int evacuated = 0, dead = 0, missing = 0;
		for (Map.Entry<UUID, State> e : players.entrySet()) {
			switch (e.getValue()) {
				case EVACUATED -> evacuated++;
				case DEAD -> dead++;
				case ALIVE -> {
					missing++;
					if (timeout) applyMia(e.getKey());
				}
			}
		}
		for (UUID id : players.keySet()) {
			ServerPlayer p = find(id);
			if (p == null) continue;
			State s = players.get(id);
			ChatFormatting color = s == State.EVACUATED ? ChatFormatting.GREEN : s == State.DEAD ? ChatFormatting.RED : ChatFormatting.GOLD;
			String sub = s == State.EVACUATED ? "title.raidOver.evac" : s == State.DEAD ? "title.raidOver.dead" : "title.raidOver.mia";
			title(p, "title.raidOver", color, sub);
			msg(p, "chat.raidOver", evacuated, dead, missing);
		}
		evacTicks.clear();
	}

	private void applyMia(UUID id) {
		ServerPlayer p = find(id);
		if (p == null) return;
		if ("lobby".equalsIgnoreCase(settings.mia)) {
			teleportLobby(p);
		} else {
			toLobby.add(id);
			run("kill " + id);
		}
	}

	// ------------------------------------------------------------------ events

	public void onDeath(LivingEntity entity, DamageSource source) {
		if (phase != Phase.RUNNING) return;
		Entity attacker = source.getEntity();
		if (entity instanceof ServerPlayer p) {
			UUID id = p.getUUID();
			if (players.get(id) != State.ALIVE) return;
			players.put(id, State.DEAD);
			toLobby.add(id);
			evacTicks.remove(id);
			if (attacker instanceof ServerPlayer k && k != p && players.get(k.getUUID()) == State.ALIVE && !sameTeam(k, p)) {
				credit(k, "kill_player", "");
			}
			tellParticipants("chat.died", p.getName().getString());
			checkEnd();
		} else if (attacker instanceof ServerPlayer k && players.get(k.getUUID()) == State.ALIVE) {
			credit(k, "kill_mob", String.valueOf(BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType())));
		}
	}

	public void onRespawn(ServerPlayer p) {
		if (toLobby.remove(p.getUUID())) teleportLobby(p);
	}

	// ------------------------------------------------------------------ tick

	public void tick() {
		if (server == null || phase != Phase.RUNNING) return;
		ticks++;
		boolean second = ticks % 20 == 0;
		for (Map.Entry<UUID, State> e : new ArrayList<>(players.entrySet())) {
			if (phase != Phase.RUNNING) return; // an evacuation may have ended the raid
			if (e.getValue() != State.ALIVE) continue;
			ServerPlayer p = find(e.getKey());
			if (p == null || !p.isAlive() || p.isSpectator()) continue;
			if (second) evalQuests(p);
			boolean inZone = tickEvac(p);
			if (second && !inZone && phase == Phase.RUNNING) hud(p);
		}
		if (phase != Phase.RUNNING) return;
		if (ticks % 10 == 0) drawZones();
		if (settings.raidMinutes > 0 && ticks >= settings.raidMinutes * 1200L) finish(true);
	}

	private void hud(ServerPlayer p) {
		String left = settings.raidMinutes > 0 ? clock(Math.max(0, settings.raidMinutes * 1200L - ticks) / 20) : "--:--";
		actionbar(p, "hud.raid", left, doneCount(p.getUUID()), questsOf(p.getUUID()).size());
	}

	private MapData.Zone zoneAt(ServerPlayer p, boolean evac) {
		String dim = p.level().dimension().toString();
		for (MapData.Zone z : map.zones) {
			if (z.isEvac() == evac && z.contains(dim, p.getX(), p.getY(), p.getZ())) return z;
		}
		return null;
	}

	/** @return true if the player stands in an evacuation zone */
	private boolean tickEvac(ServerPlayer p) {
		UUID id = p.getUUID();
		MapData.Zone z = zoneAt(p, true);
		if (z == null) {
			evacTicks.remove(id);
			return false;
		}
		if (!questsDone(id)) {
			evacTicks.remove(id);
			if (ticks % 20 == 0) actionbar(p, "evac.locked", questsRemaining(id));
			return true;
		}
		int t = evacTicks.merge(id, 1, Integer::sum);
		int need = Math.max(1, settings.evacSeconds) * 20;
		if (t >= need) {
			evacuate(p, z);
			return true;
		}
		if (t % 10 == 1) actionbar(p, "evac.countdown", z.name, (need - t + 19) / 20);
		return true;
	}

	private void evacuate(ServerPlayer p, MapData.Zone z) {
		UUID id = p.getUUID();
		players.put(id, State.EVACUATED);
		evacTicks.remove(id);
		teleportLobby(p);
		title(p, "title.evacuated", ChatFormatting.GREEN, "title.evacuated.sub");
		tellParticipants("chat.evacuated", p.getName().getString(), z.name);
		checkEnd();
	}

	// ------------------------------------------------------------------ zone outlines

	private static final double DRAW_RANGE = 48.0;

	private boolean needsZone(UUID id, String zoneName) {
		for (Quest q : questsOf(id)) {
			if (!isDone(id, q) && q.type().equals("visit_zone") && q.zoneName().equalsIgnoreCase(zoneName)) return true;
		}
		return false;
	}

	/** Evacuation zones are red while the player still has quests to do and green when they can leave; quest zones are yellow for those who need them. */
	private void drawZones() {
		for (MapData.Zone z : map.zones) {
			if (!z.complete()) continue;
			ServerLevel level = findLevel(z.dim);
			if (level == null) continue;
			for (ServerPlayer p : level.players()) {
				if (players.get(p.getUUID()) != State.ALIVE) continue;
				int rgb;
				if (z.isEvac()) {
					rgb = questsDone(p.getUUID()) ? 0x30C030 : 0xFF3030;
				} else {
					if (!needsZone(p.getUUID(), z.name)) continue;
					rgb = 0xFFD020;
				}
				drawRect(level, p, z, rgb);
			}
		}
	}

	private void drawRect(ServerLevel level, ServerPlayer p, MapData.Zone z, int rgb) {
		double x0 = z.minX(), x1 = z.maxX(), z0 = z.minZ(), z1 = z.maxZ();
		double dx = Math.max(Math.max(x0 - p.getX(), 0), p.getX() - x1);
		double dz = Math.max(Math.max(z0 - p.getZ(), 0), p.getZ() - z1);
		if (dx * dx + dz * dz > DRAW_RANGE * DRAW_RANGE) return;
		DustParticleOptions opt = new DustParticleOptions(rgb, 1.4f);
		double y = z.minY() + 0.15;
		line(level, p, opt, x0, y, z0, x1, y, z0);
		line(level, p, opt, x0, y, z1, x1, y, z1);
		line(level, p, opt, x0, y, z0, x0, y, z1);
		line(level, p, opt, x1, y, z0, x1, y, z1);
	}

	private void line(ServerLevel level, ServerPlayer p, DustParticleOptions opt,
			double ax, double ay, double az, double bx, double by, double bz) {
		double len = Math.max(Math.abs(bx - ax), Math.max(Math.abs(by - ay), Math.abs(bz - az)));
		int n = Math.max(1, (int) Math.ceil(len));
		double r2 = DRAW_RANGE * DRAW_RANGE;
		for (int i = 0; i <= n; i++) {
			double t = i / (double) n;
			double x = ax + (bx - ax) * t, y = ay + (by - ay) * t, z = az + (bz - az) * t;
			double ddx = x - p.getX(), ddy = y - p.getY(), ddz = z - p.getZ();
			if (ddx * ddx + ddy * ddy + ddz * ddz > r2) continue;
			level.sendParticles(p, opt, true, true, x, y, z, 1, 0, 0, 0, 0);
		}
	}

	// ------------------------------------------------------------------ setup check

	/** Finds everything that would stop a raid or make it unwinnable. Each entry is {translation key, argument}. */
	public List<String[]> check() {
		List<String[]> l = new ArrayList<>();
		if (map.lobby == null) l.add(err("chk.noLobby"));
		if (map.spawns.isEmpty()) l.add(err("chk.noSpawns"));
		if (map.evacZones().isEmpty()) l.add(err("chk.noEvac"));
		for (MapData.Zone z : map.zones) {
			if (!z.complete()) l.add(new String[]{"chk.zoneIncomplete", z.name});
		}
		if (map.containers.isEmpty()) l.add(err("chk.noContainers"));
		if (!loot.hasProfile("default")) l.add(err("chk.noDefaultProfile"));
		Set<String> badProfiles = new HashSet<>();
		for (MapData.ContainerRec c : map.containers) {
			if (!loot.hasProfile(c.profile) && badProfiles.add(c.profile)) l.add(new String[]{"chk.badProfile", String.valueOf(c.profile)});
		}
		for (String pr : loot.problems) l.add(new String[]{"chk.lootProblem", pr});
		if (quests.quests.isEmpty()) l.add(err("chk.noQuests"));
		if (!quests.quests.isEmpty() && quests.quests.stream().allMatch(q -> q.optional)) l.add(err("chk.allOptional"));
		for (Quest q : quests.quests) {
			String t = q.type();
			if (!Quest.TYPES.contains(t)) {
				l.add(new String[]{"chk.badType", q.id});
				continue;
			}
			if (t.equals("have_item") && !LootConfig.itemExists(q.item)) l.add(new String[]{"chk.badItem", q.id});
			if (t.equals("visit_zone")) {
				MapData.Zone z = map.zone(q.zoneName(), "quest");
				if (z == null || !z.complete()) l.add(new String[]{"chk.badZone", q.id + " -> " + q.zoneName()});
			}
			for (Quest.Reward r : q.rewards) {
				if (!LootConfig.itemExists(r.item)) l.add(new String[]{"chk.badReward", q.id + " -> " + r.item});
			}
		}
		return l;
	}
}
