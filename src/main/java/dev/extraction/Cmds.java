package dev.extraction;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;

import java.util.List;

/** /extract ... (everything except quests and status needs operator rights) */
public final class Cmds {
	private Cmds() {}

	private static final long MAX_AREA = 200_000;

	private static final SuggestionProvider<CommandSourceStack> PROFILES = (ctx, b) ->
			SharedSuggestionProvider.suggest(Raid.INSTANCE.loot.profiles.keySet().stream(), b);
	private static final SuggestionProvider<CommandSourceStack> ZONES = (ctx, b) ->
			SharedSuggestionProvider.suggest(Raid.INSTANCE.map.zones.stream().map(z -> quote(z.name)), b);

	private static String quote(String s) {
		return s.matches("[A-Za-z0-9_.+\\-]+") ? s : "\"" + s + "\"";
	}

	private static RequiredArgumentBuilder<CommandSourceStack, String> zoneArg() {
		return Commands.argument("name", StringArgumentType.string()).suggests(ZONES);
	}

	private static RequiredArgumentBuilder<CommandSourceStack, String> profileArg() {
		return Commands.argument("profile", StringArgumentType.word()).suggests(PROFILES);
	}

	private static LiteralArgumentBuilder<CommandSourceStack> admin(String name) {
		return Commands.literal(name).requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS));
	}

	private static void ok(CommandContext<CommandSourceStack> c, String key, Object... args) {
		Component msg = Lang.comp(Lang.of(c.getSource()), key, args);
		c.getSource().sendSuccess(() -> msg, false);
	}

	private static int fail(CommandContext<CommandSourceStack> c, String key, Object... args) {
		c.getSource().sendFailure(Lang.comp(Lang.of(c.getSource()), key, args));
		return 0;
	}

	private static Raid raid() {
		return Raid.INSTANCE;
	}

	private static String dimOf(CommandContext<CommandSourceStack> c) {
		return c.getSource().getLevel().dimension().toString();
	}

	private static String pos(int x, int y, int z) {
		return x + " " + y + " " + z;
	}

	public static void register(CommandDispatcher<CommandSourceStack> d) {
		LiteralArgumentBuilder<CommandSourceStack> ex = Commands.literal("extract");

		// open to everybody
		ex.then(Commands.literal("menu").executes(c -> {
			ServerPlayer p = c.getSource().getPlayer();
			if (p == null) return fail(c, "cmd.notPlayer");
			ExtractionMenu.open(p);
			return 1;
		}));
		ex.then(Commands.literal("quests").executes(Cmds::quests));
		ex.then(Commands.literal("status").executes(Cmds::status));

		// raid control
		ex.then(admin("start").executes(c -> start(c, false))
				.then(Commands.literal("ffa").executes(c -> start(c, false)))
				.then(Commands.literal("teams").executes(c -> start(c, true))));
		ex.then(admin("stop").executes(c -> {
			if (raid().phase != Raid.Phase.RUNNING) return fail(c, "err.notRunning");
			raid().abort();
			ok(c, "cmd.stopped");
			return 1;
		}));
		ex.then(admin("reload").executes(c -> {
			raid().reload();
			ok(c, "cmd.reloaded", raid().quests.quests.size(), raid().loot.profiles.size());
			return 1;
		}));
		ex.then(admin("check").executes(Cmds::check));
		ex.then(admin("autoteams").then(Commands.argument("count", com.mojang.brigadier.arguments.IntegerArgumentType.integer(2, 8)).executes(c -> {
			int n = raid().autoTeams(com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(c, "count"));
			ok(c, "cmd.autoteams", n);
			return n;
		})));

		// lobby and spawn points
		ex.then(admin("lobby").then(Commands.literal("set")
				.executes(c -> setLobby(c, null))
				.then(Commands.argument("pos", BlockPosArgument.blockPos())
						.executes(c -> setLobby(c, BlockPosArgument.getBlockPos(c, "pos"))))));
		ex.then(admin("spawn")
				.then(Commands.literal("add")
						.executes(c -> addSpawn(c, null))
						.then(Commands.argument("pos", BlockPosArgument.blockPos())
								.executes(c -> addSpawn(c, BlockPosArgument.getBlockPos(c, "pos")))))
				.then(Commands.literal("clear").executes(c -> {
					raid().map.spawns.clear();
					raid().saveMap();
					ok(c, "cmd.spawn.cleared");
					return 1;
				}))
				.then(Commands.literal("list").executes(c -> {
					ok(c, "cmd.spawn.list", raid().map.spawns.size());
					int i = 1;
					for (MapData.Spawn s : raid().map.spawns) {
						ok(c, "cmd.spawn.entry", i++, pos((int) Math.floor(s.x), (int) Math.floor(s.y), (int) Math.floor(s.z)));
					}
					return raid().map.spawns.size();
				})));

		// loot containers
		ex.then(admin("container")
				.then(Commands.literal("add").then(Commands.argument("pos", BlockPosArgument.blockPos())
						.executes(c -> addContainer(c, "default"))
						.then(profileArg().executes(c -> addContainer(c, StringArgumentType.getString(c, "profile"))))))
				.then(Commands.literal("remove").then(Commands.argument("pos", BlockPosArgument.blockPos())
						.executes(Cmds::removeContainer)))
				.then(Commands.literal("addarea").then(Commands.argument("from", BlockPosArgument.blockPos())
						.then(Commands.argument("to", BlockPosArgument.blockPos())
								.executes(c -> addArea(c, "default"))
								.then(profileArg().executes(c -> addArea(c, StringArgumentType.getString(c, "profile")))))))
				.then(Commands.literal("list").executes(Cmds::listContainers))
				.then(Commands.literal("clear").executes(c -> {
					int n = raid().map.containers.size();
					raid().map.containers.clear();
					raid().saveMap();
					ok(c, "cmd.container.cleared", n);
					return n;
				})));
		ex.then(admin("profiles").executes(c -> {
			ok(c, "cmd.profiles", String.join(", ", raid().loot.profiles.keySet()));
			return raid().loot.profiles.size();
		}));

		// evacuation and quest zones
		ex.then(admin("zone")
				.then(Commands.literal("create").then(Commands.argument("name", StringArgumentType.string())
						.then(Commands.literal("evac").executes(c -> createZone(c, "evac")))
						.then(Commands.literal("quest").executes(c -> createZone(c, "quest")))))
				.then(Commands.literal("remove").then(zoneArg().executes(Cmds::removeZone)))
				.then(Commands.literal("pos1").then(zoneArg()
						.executes(c -> zonePos(c, 1, null))
						.then(Commands.argument("pos", BlockPosArgument.blockPos())
								.executes(c -> zonePos(c, 1, BlockPosArgument.getBlockPos(c, "pos"))))))
				.then(Commands.literal("pos2").then(zoneArg()
						.executes(c -> zonePos(c, 2, null))
						.then(Commands.argument("pos", BlockPosArgument.blockPos())
								.executes(c -> zonePos(c, 2, BlockPosArgument.getBlockPos(c, "pos"))))))
				.then(Commands.literal("list").executes(Cmds::listZones)));

		d.register(ex);
	}

	// ------------------------------------------------------------------ everybody

	private static int quests(CommandContext<CommandSourceStack> c) {
		ServerPlayer p = c.getSource().getPlayer();
		if (p == null) return fail(c, "cmd.notPlayer");
		if (raid().phase != Raid.Phase.RUNNING || !raid().isParticipant(p.getUUID())) return fail(c, "err.notInRaid");
		p.sendSystemMessage(Lang.comp(Lang.of(p), "quest.header"));
		List<Component> lines = raid().questLines(p);
		for (Component line : lines) p.sendSystemMessage(line);
		return lines.size();
	}

	private static int status(CommandContext<CommandSourceStack> c) {
		Raid r = raid();
		if (r.phase != Raid.Phase.RUNNING) {
			ok(c, "cmd.status.idle", r.map.containers.size(), r.map.zones.size(), r.map.spawns.size());
			return 1;
		}
		long left = r.settings.raidMinutes > 0 ? Math.max(0, r.settings.raidMinutes * 60L - r.ticks / 20) : -1;
		String time = left < 0 ? "--:--" : String.format("%d:%02d", left / 60, left % 60);
		ok(c, "cmd.status.running", time, r.count(Raid.State.ALIVE), r.count(Raid.State.EVACUATED), r.count(Raid.State.DEAD));
		return 1;
	}

	// ------------------------------------------------------------------ raid control

	private static int start(CommandContext<CommandSourceStack> c, boolean teams) {
		String[] err = raid().start(teams);
		if (err != null) return fail(c, err[0], err[1]);
		ok(c, "cmd.started", raid().lastFilled, raid().lastMissing);
		return 1;
	}

	private static int check(CommandContext<CommandSourceStack> c) {
		List<String[]> problems = raid().check();
		if (problems.isEmpty()) {
			ok(c, "cmd.check.ok");
			return 1;
		}
		ok(c, "cmd.check.header", problems.size());
		for (String[] p : problems) ok(c, p[0], p[1]);
		return problems.size();
	}

	// ------------------------------------------------------------------ lobby / spawn

	private static int setLobby(CommandContext<CommandSourceStack> c, BlockPos at) {
		MapData m = raid().map;
		double x, y, z;
		if (at != null) {
			x = at.getX() + 0.5;
			y = at.getY();
			z = at.getZ() + 0.5;
		} else {
			x = c.getSource().getPosition().x;
			y = c.getSource().getPosition().y;
			z = c.getSource().getPosition().z;
		}
		ServerPlayer p = c.getSource().getPlayer();
		m.lobbyDim = dimOf(c);
		m.lobby = new double[]{x, y, z, p == null ? 0 : p.getYRot()};
		raid().saveMap();
		ok(c, "cmd.lobby", pos((int) Math.floor(x), (int) Math.floor(y), (int) Math.floor(z)));
		return 1;
	}

	private static int addSpawn(CommandContext<CommandSourceStack> c, BlockPos at) {
		MapData.Spawn s = new MapData.Spawn();
		s.dim = dimOf(c);
		if (at != null) {
			s.x = at.getX() + 0.5;
			s.y = at.getY();
			s.z = at.getZ() + 0.5;
		} else {
			s.x = c.getSource().getPosition().x;
			s.y = c.getSource().getPosition().y;
			s.z = c.getSource().getPosition().z;
		}
		ServerPlayer p = c.getSource().getPlayer();
		s.yaw = p == null ? 0 : p.getYRot();
		raid().map.spawns.add(s);
		raid().saveMap();
		ok(c, "cmd.spawn.added", raid().map.spawns.size(), pos((int) Math.floor(s.x), (int) Math.floor(s.y), (int) Math.floor(s.z)));
		return 1;
	}

	// ------------------------------------------------------------------ containers

	private static boolean isContainer(ServerLevel level, BlockPos p) {
		return level.getBlockEntity(p) instanceof Container;
	}

	private static void putContainer(CommandContext<CommandSourceStack> c, BlockPos p, String profile) {
		String dim = dimOf(c);
		MapData m = raid().map;
		MapData.ContainerRec old = m.containerAt(dim, p.getX(), p.getY(), p.getZ());
		if (old != null) m.containers.remove(old);
		MapData.ContainerRec rec = new MapData.ContainerRec();
		rec.dim = dim;
		rec.x = p.getX();
		rec.y = p.getY();
		rec.z = p.getZ();
		rec.profile = profile;
		m.containers.add(rec);
	}

	private static int addContainer(CommandContext<CommandSourceStack> c, String profile) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
		BlockPos p = BlockPosArgument.getBlockPos(c, "pos");
		if (!raid().loot.hasProfile(profile)) return fail(c, "cmd.profile.unknown", profile);
		if (!isContainer(c.getSource().getLevel(), p)) return fail(c, "cmd.container.notContainer", pos(p.getX(), p.getY(), p.getZ()));
		putContainer(c, p, profile);
		raid().saveMap();
		ok(c, "cmd.container.added", pos(p.getX(), p.getY(), p.getZ()), profile);
		return 1;
	}

	private static int removeContainer(CommandContext<CommandSourceStack> c) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
		BlockPos p = BlockPosArgument.getBlockPos(c, "pos");
		MapData.ContainerRec rec = raid().map.containerAt(dimOf(c), p.getX(), p.getY(), p.getZ());
		if (rec == null) return fail(c, "cmd.container.unknown", pos(p.getX(), p.getY(), p.getZ()));
		raid().map.containers.remove(rec);
		raid().saveMap();
		ok(c, "cmd.container.removed", pos(p.getX(), p.getY(), p.getZ()));
		return 1;
	}

	private static int addArea(CommandContext<CommandSourceStack> c, String profile) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
		BlockPos a = BlockPosArgument.getBlockPos(c, "from");
		BlockPos b = BlockPosArgument.getBlockPos(c, "to");
		if (!raid().loot.hasProfile(profile)) return fail(c, "cmd.profile.unknown", profile);
		int x0 = Math.min(a.getX(), b.getX()), x1 = Math.max(a.getX(), b.getX());
		int y0 = Math.min(a.getY(), b.getY()), y1 = Math.max(a.getY(), b.getY());
		int z0 = Math.min(a.getZ(), b.getZ()), z1 = Math.max(a.getZ(), b.getZ());
		long volume = (long) (x1 - x0 + 1) * (y1 - y0 + 1) * (z1 - z0 + 1);
		if (volume > MAX_AREA) return fail(c, "cmd.area.tooBig", MAX_AREA);
		ServerLevel level = c.getSource().getLevel();
		int found = 0;
		for (int x = x0; x <= x1; x++) {
			for (int y = y0; y <= y1; y++) {
				for (int z = z0; z <= z1; z++) {
					BlockPos p = new BlockPos(x, y, z);
					if (!isContainer(level, p)) continue;
					putContainer(c, p, profile);
					found++;
				}
			}
		}
		raid().saveMap();
		ok(c, "cmd.container.area", found, profile);
		return found;
	}

	private static int listContainers(CommandContext<CommandSourceStack> c) {
		MapData m = raid().map;
		ok(c, "cmd.container.list", m.containers.size());
		java.util.Map<String, Integer> perProfile = new java.util.TreeMap<>();
		for (MapData.ContainerRec r : m.containers) perProfile.merge(String.valueOf(r.profile), 1, Integer::sum);
		for (java.util.Map.Entry<String, Integer> e : perProfile.entrySet()) ok(c, "cmd.container.entry", e.getKey(), e.getValue());
		return m.containers.size();
	}

	// ------------------------------------------------------------------ zones

	private static int createZone(CommandContext<CommandSourceStack> c, String kind) {
		String name = StringArgumentType.getString(c, "name");
		if (raid().map.zone(name, null) != null) return fail(c, "cmd.zone.exists", name);
		raid().map.zones.add(new MapData.Zone(name, kind));
		raid().saveMap();
		ok(c, "cmd.zone.created", name, kind);
		return 1;
	}

	private static int removeZone(CommandContext<CommandSourceStack> c) {
		String name = StringArgumentType.getString(c, "name");
		MapData.Zone z = raid().map.zone(name, null);
		if (z == null) return fail(c, "cmd.zone.unknown", name);
		raid().map.zones.remove(z);
		raid().saveMap();
		ok(c, "cmd.zone.removed", z.name);
		return 1;
	}

	private static int zonePos(CommandContext<CommandSourceStack> c, int which, BlockPos at) {
		String name = StringArgumentType.getString(c, "name");
		MapData.Zone z = raid().map.zone(name, null);
		if (z == null) return fail(c, "cmd.zone.unknown", name);
		BlockPos bp = at != null ? at : BlockPos.containing(c.getSource().getPosition());
		int[] v = new int[]{bp.getX(), bp.getY(), bp.getZ()};
		if (which == 1) z.p1 = v;
		else z.p2 = v;
		z.dim = dimOf(c);
		raid().saveMap();
		ok(c, "cmd.zone.pos", z.name, which, pos(bp.getX(), bp.getY(), bp.getZ()));
		return 1;
	}

	private static int listZones(CommandContext<CommandSourceStack> c) {
		String lang = Lang.of(c.getSource());
		ok(c, "cmd.zone.list", raid().map.zones.size());
		for (MapData.Zone z : raid().map.zones) {
			ok(c, "cmd.zone.entry", z.name, z.kind, z.complete() ? "" : Lang.str(lang, "cmd.zone.incomplete"));
		}
		return raid().map.zones.size();
	}
}
