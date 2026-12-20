package dev.extraction;

import net.minecraft.ChatFormatting;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.level.ItemLike;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Chest-GUI (works for vanilla clients). Operators get the full hub: raid control, map (lobby, spawns, containers, zones),
 * time settings and the quest editor. Everybody else sees only their own quest progress.
 * Permissions are re-checked on every click.
 */
public final class ExtractionMenu extends ChestMenu {
	private enum Page { HUB, RAID, MAP, CONTAINERS, ZONES, ZONE_EDIT, SETTINGS, QUESTS, QUEST_EDIT, PLAYER }

	private static final int[] RADII = {4, 8, 16, 32};
	private static final int[] RAID_MINUTES = {0, 5, 10, 15, 20, 30, 45, 60, 90};
	private static final int[] EVAC_SECONDS = {3, 5, 10, 15, 20, 30, 60};
	private static final List<String> MOBS = List.of("", "minecraft:zombie", "minecraft:skeleton", "minecraft:creeper", "minecraft:spider",
			"minecraft:enderman", "minecraft:witch", "minecraft:pillager", "minecraft:drowned", "minecraft:husk", "minecraft:slime", "minecraft:blaze");
	private static final int LIST_FIRST = 9;
	private static final int LIST_MAX = 27;

	private final ServerPlayer viewer;
	private final Container container;
	private Page page;
	private String editingZone;
	private String editingQuest;
	private int radiusIdx = 1;
	private String profile = "default";
	private int autoTeams = 2;

	private ExtractionMenu(int id, Inventory inv, Container container, ServerPlayer viewer, Page page, String editing) {
		super(page == Page.PLAYER ? MenuType.GENERIC_9x3 : MenuType.GENERIC_9x6, id, inv, container, page == Page.PLAYER ? 3 : 6);
		this.container = container;
		this.viewer = viewer;
		this.page = page;
		if (page == Page.ZONE_EDIT) this.editingZone = editing;
		if (page == Page.QUEST_EDIT) this.editingQuest = editing;
		refresh();
	}

	// ------------------------------------------------------------------ opening

	public static boolean canUse(ServerPlayer p) {
		return Commands.hasPermission(Commands.LEVEL_GAMEMASTERS).test(p.createCommandSourceStack());
	}

	/** Operators: full hub. Everybody else: their own quest progress. */
	public static void open(ServerPlayer p) {
		show(p, canUse(p) ? Page.HUB : Page.PLAYER, null);
	}

	private static void show(ServerPlayer p, Page page, String editing) {
		String lang = Lang.of(p);
		int size = page == Page.PLAYER ? 27 : 54;
		p.openMenu(new SimpleMenuProvider(
				(id, inv, player) -> new ExtractionMenu(id, inv, new SimpleContainer(size), p, page, editing),
				Lang.comp(lang, page == Page.PLAYER ? "menu.titlePlayer" : "menu.title")));
	}

	// ------------------------------------------------------------------ chat input (rename zone, quest title)

	private record Pending(String kind, String target) {}

	private static final Map<UUID, Pending> PENDING = new HashMap<>();

	/** @return true if the message was consumed as input for the menu (and must not appear in chat) */
	public static boolean handleChat(ServerPlayer sender, String text) {
		Pending p = PENDING.remove(sender.getUUID());
		if (p == null) return false;
		String lang = Lang.of(sender);
		if (!canUse(sender)) return true;
		text = text.trim();
		String low = text.toLowerCase();
		boolean cancel = text.isEmpty() || low.equals("cancel") || low.equals("отмена") || low.equals("скасувати") || low.equals("abbrechen");
		Raid raid = Raid.INSTANCE;
		if (!cancel) {
			if (p.kind().equals("quest")) {
				Quest q = raid.quests.find(p.target());
				if (q != null) {
					for (String code : Lang.CODES) q.title.put(code, text);
					raid.quests.save();
					sender.sendSystemMessage(Lang.comp(lang, "msg.titleSet", text));
				}
			} else if (p.kind().equals("zone")) {
				MapData.Zone z = raid.map.zone(p.target(), null);
				if (z != null) {
					MapData.Zone other = raid.map.zone(text, null);
					if (other != null && other != z) {
						sender.sendSystemMessage(Lang.comp(lang, "cmd.zone.exists", text));
					} else {
						String old = z.name;
						z.name = text;
						for (Quest q : raid.quests.quests) if (q.zoneName().equalsIgnoreCase(old)) q.zone = text;
						raid.quests.save();
						raid.saveMap();
						sender.sendSystemMessage(Lang.comp(lang, "msg.zoneRenamed", old, text));
						show(sender, Page.ZONE_EDIT, text);
						return true;
					}
				}
			}
		}
		if (p.kind().equals("quest")) show(sender, Page.QUEST_EDIT, p.target());
		else show(sender, Page.ZONE_EDIT, p.target());
		return true;
	}

	// ------------------------------------------------------------------ item helpers

	private static ItemStack item(ItemLike it, String name, ChatFormatting color, String... lore) {
		ItemStack s = new ItemStack(it);
		s.set(DataComponents.CUSTOM_NAME, Component.literal(name).setStyle(Style.EMPTY.withItalic(false).withColor(color)));
		if (lore.length > 0) {
			List<Component> l = new ArrayList<>();
			for (String line : lore) l.add(Component.literal(line).setStyle(Style.EMPTY.withItalic(false).withColor(ChatFormatting.GRAY)));
			s.set(DataComponents.LORE, new ItemLore(l));
		}
		return s;
	}

	private static ItemStack filler() {
		return item(Items.STAINED_GLASS_PANE.gray(), " ", ChatFormatting.DARK_GRAY);
	}

	private interface Setter {
		void set(int slot, ItemStack s);
	}

	private static void back(Setter c, String lang) {
		c.set(49, item(Items.OAK_DOOR, Lang.str(lang, "item.back"), ChatFormatting.YELLOW));
	}

	private static String coords(int[] p, String lang) {
		return p == null ? Lang.str(lang, "item.notSet") : p[0] + " " + p[1] + " " + p[2];
	}

	private static String itemName(String id) {
		Item it = LootConfig.findItem(id);
		return it == null ? id : new ItemStack(it).getHoverName().getString();
	}

	private static String minutesText(String lang, int m) {
		return m <= 0 ? Lang.str(lang, "value.off") : Lang.str(lang, "value.minutes", m);
	}

	private static int cycleInt(int[] values, int current, boolean forward) {
		int best = 0;
		for (int i = 0; i < values.length; i++) if (Math.abs(values[i] - current) < Math.abs(values[best] - current)) best = i;
		int n = values.length;
		return values[(best + (forward ? 1 : n - 1)) % n];
	}

	private static String cycleString(List<String> values, String current, boolean forward) {
		int i = Math.max(0, values.indexOf(current));
		int n = values.size();
		return values.get((i + (forward ? 1 : n - 1)) % n);
	}

	private Raid raid() {
		return Raid.INSTANCE;
	}

	private String selectedProfile() {
		if (!raid().loot.profiles.containsKey(profile)) {
			profile = raid().loot.profiles.containsKey("default") || raid().loot.profiles.isEmpty()
					? "default" : raid().loot.profiles.keySet().iterator().next();
		}
		return profile;
	}

	// ------------------------------------------------------------------ rendering

	private void refresh() {
		String lang = Lang.of(viewer);
		for (int i = 0; i < container.getContainerSize(); i++) container.setItem(i, filler());
		Setter c = container::setItem;
		switch (page) {
			case HUB -> renderHub(c, lang);
			case RAID -> renderRaid(c, lang);
			case MAP -> renderMap(c, lang);
			case CONTAINERS -> renderContainers(c, lang);
			case ZONES -> renderZones(c, lang);
			case ZONE_EDIT -> renderZoneEdit(c, lang);
			case SETTINGS -> renderSettings(c, lang);
			case QUESTS -> renderQuests(c, lang);
			case QUEST_EDIT -> renderQuestEdit(c, lang);
			case PLAYER -> renderPlayer(c, lang);
		}
	}

	private String stateText(String lang) {
		Raid r = raid();
		if (r.phase != Raid.Phase.RUNNING) return Lang.str(lang, "menu.state.idle");
		long left = r.settings.raidMinutes > 0 ? Math.max(0, r.settings.raidMinutes * 60L - r.ticks / 20) : -1;
		String time = left < 0 ? "--:--" : String.format("%d:%02d", left / 60, left % 60);
		return Lang.str(lang, "menu.state.running", time, r.count(Raid.State.ALIVE), r.count(Raid.State.EVACUATED), r.count(Raid.State.DEAD));
	}

	private void renderHub(Setter c, String lang) {
		Raid r = raid();
		c.set(4, item(Items.NETHER_STAR, Lang.str(lang, "menu.title"), ChatFormatting.GOLD, stateText(lang)));
		c.set(20, item(Items.CLOCK, Lang.str(lang, "menu.hub.raid"), ChatFormatting.GREEN, Lang.str(lang, "menu.hub.raid.lore")));
		c.set(22, item(Items.BEACON, Lang.str(lang, "menu.hub.map"), ChatFormatting.GOLD, Lang.str(lang, "menu.hub.map.lore")));
		c.set(24, item(Items.COMPARATOR, Lang.str(lang, "menu.hub.settings"), ChatFormatting.LIGHT_PURPLE, Lang.str(lang, "menu.hub.settings.lore")));
		c.set(31, item(Items.WRITABLE_BOOK, Lang.str(lang, "menu.hub.quests"), ChatFormatting.AQUA,
				Lang.str(lang, "menu.hub.quests.lore", r.quests.quests.size())));
		c.set(38, item(Items.BOOK, Lang.str(lang, "menu.hub.reload"), ChatFormatting.YELLOW, Lang.str(lang, "menu.hub.reload.lore")));
		c.set(42, item(Items.COMPASS, Lang.str(lang, "menu.hub.check"), ChatFormatting.YELLOW, Lang.str(lang, "menu.hub.check.lore")));
	}

	private void renderRaid(Setter c, String lang) {
		c.set(4, item(Items.CLOCK, Lang.str(lang, "menu.hub.raid"), ChatFormatting.GREEN, stateText(lang)));
		c.set(20, item(Items.CONCRETE.lime(), Lang.str(lang, "item.startFfa"), ChatFormatting.GREEN, Lang.str(lang, "item.startFfa.lore")));
		c.set(22, item(Items.CONCRETE.yellow(), Lang.str(lang, "item.startTeams"), ChatFormatting.YELLOW, Lang.str(lang, "item.startTeams.lore")));
		c.set(24, item(Items.CONCRETE.red(), Lang.str(lang, "item.stop"), ChatFormatting.RED));
		c.set(31, item(Items.BANNER.white(), Lang.str(lang, "item.autoTeams", autoTeams), ChatFormatting.AQUA,
				Lang.str(lang, "item.autoTeams.lore"), Lang.str(lang, "item.leftApply"), Lang.str(lang, "item.rightChange")));
		back(c, lang);
	}

	private void renderMap(Setter c, String lang) {
		MapData m = raid().map;
		String lobby = m.lobby == null ? Lang.str(lang, "item.notSet")
				: (int) Math.floor(m.lobby[0]) + " " + (int) Math.floor(m.lobby[1]) + " " + (int) Math.floor(m.lobby[2]);
		c.set(4, item(Items.BEACON, Lang.str(lang, "menu.hub.map"), ChatFormatting.GOLD));
		c.set(19, item(Items.ENDER_PEARL, Lang.str(lang, "item.lobby", lobby), ChatFormatting.AQUA, Lang.str(lang, "item.lobby.lore")));
		c.set(21, item(Items.COMPASS, Lang.str(lang, "item.spawns", m.spawns.size()), ChatFormatting.GREEN,
				Lang.str(lang, "item.spawns.lore"), Lang.str(lang, "item.leftAdd"), Lang.str(lang, "item.rightClear")));
		c.set(23, item(Items.CHEST, Lang.str(lang, "item.containers", m.containers.size()), ChatFormatting.GOLD, Lang.str(lang, "item.open")));
		c.set(25, item(Items.ENDER_EYE, Lang.str(lang, "item.zones", m.zones.size()), ChatFormatting.LIGHT_PURPLE, Lang.str(lang, "item.open")));
		back(c, lang);
	}

	private void renderContainers(Setter c, String lang) {
		MapData m = raid().map;
		Map<String, Integer> per = new java.util.TreeMap<>();
		for (MapData.ContainerRec r : m.containers) per.merge(String.valueOf(r.profile), 1, Integer::sum);
		List<String> lore = new ArrayList<>();
		for (Map.Entry<String, Integer> e : per.entrySet()) lore.add(e.getKey() + ": " + e.getValue());
		c.set(4, item(Items.CHEST, Lang.str(lang, "item.containers", m.containers.size()), ChatFormatting.GOLD, lore.toArray(new String[0])));
		int radius = RADII[radiusIdx];
		c.set(20, item(Items.COMPARATOR, Lang.str(lang, "item.radius", radius), ChatFormatting.WHITE,
				Lang.str(lang, "item.radius.lore"), Lang.str(lang, "item.leftRightChange")));
		LootConfig.Profile pr = raid().loot.profiles.get(selectedProfile());
		List<String> plore = new ArrayList<>();
		plore.add(Lang.str(lang, "item.profile.lore"));
		if (pr != null && pr.weights != null) {
			int total = 0;
			for (Integer w : pr.weights.values()) if (w != null && w > 0) total += w;
			for (Map.Entry<String, Integer> e : pr.weights.entrySet()) {
				if (e.getValue() == null || e.getValue() <= 0 || total <= 0) continue;
				plore.add(e.getKey() + ": " + Math.round(e.getValue() * 1000.0 / total) / 10.0 + "%");
			}
		}
		plore.add(Lang.str(lang, "item.leftRightChange"));
		c.set(22, item(Items.BOOK, Lang.str(lang, "item.profile", selectedProfile()), ChatFormatting.AQUA, plore.toArray(new String[0])));
		c.set(29, item(Items.CONCRETE.lime(), Lang.str(lang, "item.regArea", radius, selectedProfile()), ChatFormatting.GREEN, Lang.str(lang, "item.regArea.lore")));
		c.set(31, item(Items.CONCRETE.red(), Lang.str(lang, "item.unregArea", radius), ChatFormatting.RED));
		c.set(33, item(Items.BARRIER, Lang.str(lang, "item.unregAll"), ChatFormatting.DARK_RED, Lang.str(lang, "item.shiftConfirm")));
		back(c, lang);
	}

	private void renderZones(Setter c, String lang) {
		MapData m = raid().map;
		c.set(4, item(Items.ENDER_EYE, Lang.str(lang, "item.zones", m.zones.size()), ChatFormatting.LIGHT_PURPLE, Lang.str(lang, "item.zones.lore")));
		for (int i = 0; i < m.zones.size() && i < LIST_MAX; i++) {
			MapData.Zone z = m.zones.get(i);
			ItemLike icon = z.isEvac() ? Items.CONCRETE.lime() : Items.CONCRETE.yellow();
			String state = z.complete() ? "" : " " + Lang.str(lang, "cmd.zone.incomplete");
			c.set(LIST_FIRST + i, item(icon, z.name + state, z.isEvac() ? ChatFormatting.GREEN : ChatFormatting.YELLOW,
					Lang.str(lang, z.isEvac() ? "zone.kind.evac" : "zone.kind.quest"),
					Lang.str(lang, "item.corner", 1, coords(z.p1, lang)), Lang.str(lang, "item.corner", 2, coords(z.p2, lang)),
					Lang.str(lang, "item.open")));
		}
		c.set(45, item(Items.CONCRETE.lime(), Lang.str(lang, "item.newEvac"), ChatFormatting.GREEN));
		c.set(46, item(Items.CONCRETE.yellow(), Lang.str(lang, "item.newQuestZone"), ChatFormatting.YELLOW));
		back(c, lang);
	}

	private void renderZoneEdit(Setter c, String lang) {
		MapData.Zone z = raid().map.zone(editingZone, null);
		if (z == null) {
			page = Page.ZONES;
			renderZones(c, lang);
			return;
		}
		c.set(4, item(z.isEvac() ? Items.CONCRETE.lime() : Items.CONCRETE.yellow(), z.name, z.isEvac() ? ChatFormatting.GREEN : ChatFormatting.YELLOW,
				Lang.str(lang, z.isEvac() ? "zone.kind.evac" : "zone.kind.quest")));
		c.set(20, item(Items.CONCRETE.white(), Lang.str(lang, "item.corner1"), ChatFormatting.WHITE, coords(z.p1, lang), Lang.str(lang, "item.setHere")));
		c.set(22, item(Items.CONCRETE.white(), Lang.str(lang, "item.corner2"), ChatFormatting.WHITE, coords(z.p2, lang), Lang.str(lang, "item.setHere")));
		c.set(24, item(Items.NAME_TAG, Lang.str(lang, "item.rename"), ChatFormatting.AQUA, Lang.str(lang, "item.rename.lore")));
		c.set(40, item(Items.BARRIER, Lang.str(lang, "item.delete"), ChatFormatting.DARK_RED, Lang.str(lang, "item.shiftConfirm")));
		back(c, lang);
	}

	private void renderSettings(Setter c, String lang) {
		Settings s = raid().settings;
		c.set(4, item(Items.COMPARATOR, Lang.str(lang, "menu.hub.settings"), ChatFormatting.LIGHT_PURPLE));
		c.set(10, item(Items.STAINED_GLASS_PANE.red(), "-", ChatFormatting.RED));
		c.set(11, item(Items.CLOCK, Lang.str(lang, "item.raidTime", minutesText(lang, s.raidMinutes)), ChatFormatting.WHITE, Lang.str(lang, "item.raidTime.lore")));
		c.set(12, item(Items.STAINED_GLASS_PANE.lime(), "+", ChatFormatting.GREEN));
		c.set(14, item(Items.STAINED_GLASS_PANE.red(), "-", ChatFormatting.RED));
		c.set(15, item(Items.CLOCK, Lang.str(lang, "item.evacTime", s.evacSeconds), ChatFormatting.WHITE, Lang.str(lang, "item.evacTime.lore")));
		c.set(16, item(Items.STAINED_GLASS_PANE.lime(), "+", ChatFormatting.GREEN));
		int pool = raid().quests.quests.size();
		boolean allQ = s.questsPerPlayer <= 0 || s.questsPerPlayer >= pool;
		c.set(19, item(Items.STAINED_GLASS_PANE.red(), "-", ChatFormatting.RED));
		c.set(20, item(Items.WRITABLE_BOOK, Lang.str(lang, "item.questsPerPlayer",
				allQ ? Lang.str(lang, "value.allQuests", pool) : String.valueOf(s.questsPerPlayer)), ChatFormatting.AQUA,
				Lang.str(lang, "item.questsPerPlayer.lore", pool), Lang.str(lang, "item.questsPerPlayer.lore2")));
		c.set(21, item(Items.STAINED_GLASS_PANE.lime(), "+", ChatFormatting.GREEN));
		boolean kill = !"lobby".equalsIgnoreCase(s.mia);
		c.set(30, item(Items.LEVER, Lang.str(lang, "item.mia", Lang.str(lang, kill ? "value.mia.kill" : "value.mia.lobby")), ChatFormatting.AQUA,
				Lang.str(lang, "item.mia.lore"), Lang.str(lang, "item.clickToggle")));
		back(c, lang);
	}

	private static ItemLike questIcon(Quest q) {
		return switch (q.type()) {
			case "kill_player" -> Items.IRON_SWORD;
			case "kill_mob" -> Items.BOW;
			case "visit_zone" -> Items.COMPASS;
			case "survive" -> Items.CLOCK;
			default -> {
				Item it = LootConfig.findItem(q.item);
				yield it == null ? Items.CHEST : it;
			}
		};
	}

	private static String describe(String lang, Quest q) {
		return switch (q.type()) {
			case "kill_player" -> Lang.str(lang, "qtype.kill_player", q.required());
			case "kill_mob" -> Lang.str(lang, "qtype.kill_mob", q.required(),
					q.entityId().isEmpty() ? Lang.str(lang, "value.anyMob") : q.entityId().replace("minecraft:", ""));
			case "have_item" -> Lang.str(lang, q.consume ? "qtype.have_item.consume" : "qtype.have_item", q.required(), itemName(q.item));
			case "visit_zone" -> Lang.str(lang, "qtype.visit_zone", q.zoneName().isEmpty() ? Lang.str(lang, "item.notSet") : q.zoneName());
			case "survive" -> Lang.str(lang, "qtype.survive", Math.max(1, q.minutes));
			default -> q.type();
		};
	}

	private void renderQuests(Setter c, String lang) {
		List<Quest> list = raid().quests.quests;
		c.set(4, item(Items.WRITABLE_BOOK, Lang.str(lang, "menu.hub.quests"), ChatFormatting.AQUA, Lang.str(lang, "menu.hub.quests.lore", list.size())));
		for (int i = 0; i < list.size() && i < LIST_MAX; i++) {
			Quest q = list.get(i);
			c.set(LIST_FIRST + i, item(questIcon(q), q.title(lang), q.optional ? ChatFormatting.AQUA : ChatFormatting.GREEN,
					describe(lang, q), Lang.str(lang, q.optional ? "quest.optional" : "quest.required"),
					Lang.str(lang, "item.rewardsCount", q.rewards.size()), Lang.str(lang, "item.open")));
		}
		c.set(45, item(Items.CONCRETE.lime(), Lang.str(lang, "item.newQuest"), ChatFormatting.GREEN));
		back(c, lang);
	}

	private void renderQuestEdit(Setter c, String lang) {
		Quest q = raid().quests.find(editingQuest == null ? "" : editingQuest);
		if (q == null) {
			page = Page.QUESTS;
			renderQuests(c, lang);
			return;
		}
		String t = q.type();
		c.set(4, item(questIcon(q), q.title(lang), ChatFormatting.GOLD, describe(lang, q), "id: " + q.id));
		c.set(10, item(Items.COMPARATOR, Lang.str(lang, "item.type", Lang.str(lang, "qname." + t)), ChatFormatting.WHITE,
				Lang.str(lang, "item.leftRightChange")));
		boolean hasAmount = !t.equals("visit_zone");
		if (hasAmount) {
			boolean minutes = t.equals("survive");
			int value = minutes ? Math.max(1, q.minutes) : Math.max(1, q.count);
			c.set(11, item(Items.STAINED_GLASS_PANE.red(), "-", ChatFormatting.RED, Lang.str(lang, "item.shift5")));
			c.set(12, item(Items.PAPER, Lang.str(lang, minutes ? "item.minutes" : "item.count", value), ChatFormatting.WHITE));
			c.set(13, item(Items.STAINED_GLASS_PANE.lime(), "+", ChatFormatting.GREEN, Lang.str(lang, "item.shift5")));
		}
		switch (t) {
			case "kill_mob" -> c.set(15, item(Items.BONE, Lang.str(lang, "item.mob",
					q.entityId().isEmpty() ? Lang.str(lang, "value.anyMob") : q.entityId().replace("minecraft:", "")), ChatFormatting.WHITE,
					Lang.str(lang, "item.leftRightChange")));
			case "have_item" -> {
				Item it = LootConfig.findItem(q.item);
				c.set(15, item(it == null ? Items.BARRIER : it, Lang.str(lang, "item.needItem", it == null ? Lang.str(lang, "item.notSet") : itemName(q.item)),
						ChatFormatting.WHITE, Lang.str(lang, "item.needItem.lore")));
				c.set(16, item(Items.LEVER, Lang.str(lang, "item.consume", Lang.str(lang, q.consume ? "value.yes" : "value.no")), ChatFormatting.AQUA,
						Lang.str(lang, "item.consume.lore"), Lang.str(lang, "item.clickToggle")));
			}
			case "visit_zone" -> c.set(15, item(Items.ENDER_EYE, Lang.str(lang, "item.questZone", q.zoneName().isEmpty() ? Lang.str(lang, "item.notSet") : q.zoneName()),
					ChatFormatting.WHITE, Lang.str(lang, "item.questZone.lore"), Lang.str(lang, "item.leftRightChange")));
			default -> { }
		}
		c.set(19, item(Items.NAME_TAG, Lang.str(lang, "item.title"), ChatFormatting.AQUA, q.title(lang), Lang.str(lang, "item.title.lore")));
		c.set(21, item(Items.LEVER, Lang.str(lang, "item.optional", Lang.str(lang, q.optional ? "value.yes" : "value.no")), ChatFormatting.AQUA,
				Lang.str(lang, "item.optional.lore"), Lang.str(lang, "item.clickToggle")));
		List<String> rl = new ArrayList<>();
		for (Quest.Reward r : q.rewards) rl.add(r.count + " x " + itemName(r.item));
		rl.add(Lang.str(lang, "item.rewards.lore"));
		rl.add(Lang.str(lang, "item.rewards.add"));
		rl.add(Lang.str(lang, "item.rewards.remove"));
		rl.add(Lang.str(lang, "item.rewards.clear"));
		c.set(23, item(Items.DIAMOND, Lang.str(lang, "item.rewards", q.rewards.size()), ChatFormatting.GOLD, rl.toArray(new String[0])));
		c.set(40, item(Items.BARRIER, Lang.str(lang, "item.delete"), ChatFormatting.DARK_RED, Lang.str(lang, "item.shiftConfirm")));
		back(c, lang);
	}

	private void renderPlayer(Setter c, String lang) {
		Raid r = raid();
		boolean in = r.phase == Raid.Phase.RUNNING && r.isParticipant(viewer.getUUID());
		c.set(4, item(Items.NETHER_STAR, Lang.str(lang, "menu.titlePlayer"), ChatFormatting.GOLD,
				in ? stateText(lang) : Lang.str(lang, "menu.state.notIn")));
		if (!in) return;
		List<Quest> list = r.questsOf(viewer.getUUID());
		for (int i = 0; i < list.size() && i < 17; i++) {
			Quest q = list.get(i);
			boolean done = r.isDone(viewer.getUUID(), q);
			int n = done ? q.required() : r.getProgress(viewer.getUUID(), q);
			c.set(9 + i, item(questIcon(q), q.title(lang), done ? ChatFormatting.GREEN : ChatFormatting.WHITE,
					describe(lang, q), Lang.str(lang, "item.progress", n, q.required()),
					Lang.str(lang, q.optional ? "quest.optional" : "quest.required"),
					Lang.str(lang, done ? "quest.statusDone" : "quest.statusOpen")));
		}
		c.set(26, item(r.questsDone(viewer.getUUID()) ? Items.CONCRETE.lime() : Items.CONCRETE.red(),
				Lang.str(lang, r.questsDone(viewer.getUUID()) ? "item.evacOpen" : "item.evacClosed"),
				r.questsDone(viewer.getUUID()) ? ChatFormatting.GREEN : ChatFormatting.RED));
	}

	// ------------------------------------------------------------------ clicks

	@Override
	public void clicked(int slotId, int button, ContainerInput input, Player player) {
		if (!(player instanceof ServerPlayer sp)) return;
		if (slotId < 0 || slotId >= container.getContainerSize()) return;
		String lang = Lang.of(sp);
		if (page == Page.PLAYER) return; // read-only

		if (!canUse(sp)) { // permission was taken away while the menu was open
			sp.sendSystemMessage(Lang.comp(lang, "cmd.noPermission"));
			open(sp);
			return;
		}
		boolean shift = input == ContainerInput.QUICK_MOVE;
		boolean right = button == 1;
		switch (page) {
			case HUB -> clickHub(sp, slotId, lang);
			case RAID -> clickRaid(sp, slotId, right, lang);
			case MAP -> clickMap(sp, slotId, right, lang);
			case CONTAINERS -> clickContainers(sp, slotId, right, shift, lang);
			case ZONES -> clickZones(sp, slotId);
			case ZONE_EDIT -> clickZoneEdit(sp, slotId, shift, lang);
			case SETTINGS -> clickSettings(slotId);
			case QUESTS -> clickQuests(slotId);
			case QUEST_EDIT -> clickQuestEdit(sp, slotId, right, shift, lang);
			default -> { }
		}
		refresh();
		broadcastChanges();
	}

	private void go(Page p) {
		page = p;
	}

	private void clickHub(ServerPlayer sp, int slot, String lang) {
		switch (slot) {
			case 20 -> go(Page.RAID);
			case 22 -> go(Page.MAP);
			case 24 -> go(Page.SETTINGS);
			case 31 -> go(Page.QUESTS);
			case 38 -> {
				raid().reload();
				sp.sendSystemMessage(Lang.comp(lang, "cmd.reloaded", raid().quests.quests.size(), raid().loot.profiles.size()));
			}
			case 42 -> {
				List<String[]> problems = raid().check();
				if (problems.isEmpty()) {
					sp.sendSystemMessage(Lang.comp(lang, "cmd.check.ok"));
				} else {
					sp.sendSystemMessage(Lang.comp(lang, "cmd.check.header", problems.size()));
					for (String[] p : problems) sp.sendSystemMessage(Lang.comp(lang, p[0], p[1]));
				}
			}
			default -> { }
		}
	}

	private void clickRaid(ServerPlayer sp, int slot, boolean right, String lang) {
		switch (slot) {
			case 20, 22 -> {
				String[] err = raid().start(slot == 22);
				if (err != null) sp.sendSystemMessage(Lang.comp(lang, err[0], err[1]));
			}
			case 24 -> {
				if (raid().phase == Raid.Phase.RUNNING) raid().abort();
				else sp.sendSystemMessage(Lang.comp(lang, "err.notRunning"));
			}
			case 31 -> {
				if (right) {
					autoTeams = autoTeams >= 8 ? 2 : autoTeams + 1;
				} else {
					int n = raid().autoTeams(autoTeams);
					sp.sendSystemMessage(Lang.comp(lang, "cmd.autoteams", n));
				}
			}
			case 49 -> go(Page.HUB);
			default -> { }
		}
	}

	private static String pos(int x, int y, int z) {
		return x + " " + y + " " + z;
	}

	private void clickMap(ServerPlayer sp, int slot, boolean right, String lang) {
		MapData m = raid().map;
		switch (slot) {
			case 19 -> {
				m.lobbyDim = sp.level().dimension().toString();
				m.lobby = new double[]{sp.getX(), sp.getY(), sp.getZ(), sp.getYRot()};
				raid().saveMap();
				sp.sendSystemMessage(Lang.comp(lang, "cmd.lobby", pos((int) Math.floor(sp.getX()), (int) Math.floor(sp.getY()), (int) Math.floor(sp.getZ()))));
			}
			case 21 -> {
				if (right) {
					m.spawns.clear();
					sp.sendSystemMessage(Lang.comp(lang, "cmd.spawn.cleared"));
				} else {
					MapData.Spawn s = new MapData.Spawn();
					s.dim = sp.level().dimension().toString();
					s.x = sp.getX();
					s.y = sp.getY();
					s.z = sp.getZ();
					s.yaw = sp.getYRot();
					m.spawns.add(s);
					sp.sendSystemMessage(Lang.comp(lang, "cmd.spawn.added", m.spawns.size(),
							pos((int) Math.floor(s.x), (int) Math.floor(s.y), (int) Math.floor(s.z))));
				}
				raid().saveMap();
			}
			case 23 -> go(Page.CONTAINERS);
			case 25 -> go(Page.ZONES);
			case 49 -> go(Page.HUB);
			default -> { }
		}
	}

	private void clickContainers(ServerPlayer sp, int slot, boolean right, boolean shift, String lang) {
		int radius = RADII[radiusIdx];
		ServerLevel level = sp.createCommandSourceStack().getLevel();
		switch (slot) {
			case 20 -> radiusIdx = (radiusIdx + (right ? RADII.length - 1 : 1)) % RADII.length;
			case 22 -> {
				List<String> names = new ArrayList<>(raid().loot.profiles.keySet());
				if (!names.isEmpty()) profile = cycleString(names, selectedProfile(), !right);
			}
			case 29 -> {
				if (!raid().loot.hasProfile(selectedProfile())) {
					sp.sendSystemMessage(Lang.comp(lang, "cmd.profile.unknown", selectedProfile()));
					return;
				}
				int n = raid().registerArea(level, sp.blockPosition(), radius, selectedProfile());
				sp.sendSystemMessage(Lang.comp(lang, "cmd.container.area", n, selectedProfile()));
			}
			case 31 -> {
				int n = raid().unregisterArea(level.dimension().toString(), sp.blockPosition(), radius);
				sp.sendSystemMessage(Lang.comp(lang, "cmd.container.cleared", n));
			}
			case 33 -> {
				if (!shift) {
					sp.sendSystemMessage(Lang.comp(lang, "msg.shiftNeeded"));
					return;
				}
				int n = raid().map.containers.size();
				raid().map.containers.clear();
				raid().saveMap();
				sp.sendSystemMessage(Lang.comp(lang, "cmd.container.cleared", n));
			}
			case 49 -> go(Page.MAP);
			default -> { }
		}
	}

	private String freeZoneName(String base) {
		for (int i = 1; ; i++) {
			if (raid().map.zone(base + i, null) == null) return base + i;
		}
	}

	private void clickZones(ServerPlayer sp, int slot) {
		MapData m = raid().map;
		if (slot >= LIST_FIRST && slot < LIST_FIRST + LIST_MAX) {
			int i = slot - LIST_FIRST;
			if (i < m.zones.size()) {
				editingZone = m.zones.get(i).name;
				go(Page.ZONE_EDIT);
			}
			return;
		}
		switch (slot) {
			case 45, 46 -> {
				if (m.zones.size() >= LIST_MAX) return;
				boolean evac = slot == 45;
				MapData.Zone z = new MapData.Zone(freeZoneName(evac ? "evac" : "quest"), evac ? "evac" : "quest");
				m.zones.add(z);
				raid().saveMap();
				editingZone = z.name;
				go(Page.ZONE_EDIT);
			}
			case 49 -> go(Page.MAP);
			default -> { }
		}
	}

	private void clickZoneEdit(ServerPlayer sp, int slot, boolean shift, String lang) {
		MapData.Zone z = raid().map.zone(editingZone, null);
		if (z == null) {
			go(Page.ZONES);
			return;
		}
		switch (slot) {
			case 20, 22 -> {
				int[] v = new int[]{sp.blockPosition().getX(), sp.blockPosition().getY(), sp.blockPosition().getZ()};
				if (slot == 20) z.p1 = v;
				else z.p2 = v;
				z.dim = sp.level().dimension().toString();
				raid().saveMap();
				sp.sendSystemMessage(Lang.comp(lang, "cmd.zone.pos", z.name, slot == 20 ? 1 : 2, pos(v[0], v[1], v[2])));
			}
			case 24 -> {
				PENDING.put(sp.getUUID(), new Pending("zone", z.name));
				sp.closeContainer();
				sp.sendSystemMessage(Lang.comp(lang, "msg.typeZoneName", z.name));
			}
			case 40 -> {
				if (!shift) {
					sp.sendSystemMessage(Lang.comp(lang, "msg.shiftNeeded"));
					return;
				}
				raid().map.zones.remove(z);
				raid().saveMap();
				sp.sendSystemMessage(Lang.comp(lang, "cmd.zone.removed", z.name));
				go(Page.ZONES);
			}
			case 49 -> go(Page.ZONES);
			default -> { }
		}
	}

	private void clickSettings(int slot) {
		Settings s = raid().settings;
		switch (slot) {
			case 10, 12 -> s.raidMinutes = cycleInt(RAID_MINUTES, s.raidMinutes, slot == 12);
			case 14, 16 -> s.evacSeconds = cycleInt(EVAC_SECONDS, s.evacSeconds, slot == 16);
			case 19, 21 -> {
				int pool = raid().quests.quests.size();
				// values: 1, 2, ... pool-1, then "all" (stored as 0)
				int cur = s.questsPerPlayer <= 0 || s.questsPerPlayer >= pool ? pool : s.questsPerPlayer;
				int v = slot == 21 ? (cur >= pool ? 1 : cur + 1) : (cur <= 1 ? pool : cur - 1);
				s.questsPerPlayer = v >= pool ? 0 : v;
			}
			case 30 -> s.mia = "lobby".equalsIgnoreCase(s.mia) ? "kill" : "lobby";
			case 49 -> go(Page.HUB);
			default -> { return; }
		}
		s.save();
	}

	private String freeQuestId() {
		for (int i = 1; ; i++) {
			if (raid().quests.find("q" + i) == null) return "q" + i;
		}
	}

	private void clickQuests(int slot) {
		List<Quest> list = raid().quests.quests;
		if (slot >= LIST_FIRST && slot < LIST_FIRST + LIST_MAX) {
			int i = slot - LIST_FIRST;
			if (i < list.size()) {
				editingQuest = list.get(i).id;
				go(Page.QUEST_EDIT);
			}
			return;
		}
		switch (slot) {
			case 45 -> {
				if (list.size() >= LIST_MAX) return;
				Quest q = new Quest();
				q.id = freeQuestId();
				q.type = "kill_mob";
				q.count = 5;
				for (String code : Lang.CODES) q.title.put(code, "Quest " + q.id.substring(1));
				list.add(q);
				raid().quests.save();
				editingQuest = q.id;
				go(Page.QUEST_EDIT);
			}
			case 49 -> go(Page.HUB);
			default -> { }
		}
	}

	private void clickQuestEdit(ServerPlayer sp, int slot, boolean right, boolean shift, String lang) {
		Quest q = raid().quests.find(editingQuest == null ? "" : editingQuest);
		if (q == null) {
			go(Page.QUESTS);
			return;
		}
		String t = q.type();
		boolean changed = true;
		switch (slot) {
			case 10 -> q.type = cycleString(Quest.TYPES, Quest.TYPES.contains(t) ? t : Quest.TYPES.get(0), !right);
			case 11, 13 -> {
				int step = (shift ? 5 : 1) * (slot == 13 ? 1 : -1);
				if (t.equals("survive")) q.minutes = Math.max(1, Math.min(240, Math.max(1, q.minutes) + step));
				else if (!t.equals("visit_zone")) q.count = Math.max(1, Math.min(999, Math.max(1, q.count) + step));
			}
			case 15 -> {
				switch (t) {
					case "kill_mob" -> q.entity = cycleString(MOBS, q.entityId().isEmpty() ? "" : q.entityId(), !right);
					case "have_item" -> {
						ItemStack held = sp.getMainHandItem();
						if (held.isEmpty()) {
							sp.sendSystemMessage(Lang.comp(lang, "msg.holdItem"));
							changed = false;
						} else {
							q.item = String.valueOf(BuiltInRegistries.ITEM.getKey(held.getItem()));
						}
					}
					case "visit_zone" -> {
						List<String> zones = new ArrayList<>();
						for (MapData.Zone z : raid().map.zones) if (!z.isEvac()) zones.add(z.name);
						if (zones.isEmpty()) {
							sp.sendSystemMessage(Lang.comp(lang, "msg.noQuestZones"));
							changed = false;
						} else {
							int i = zones.indexOf(q.zoneName());
							q.zone = zones.get(((i < 0 ? (right ? 0 : -1) : i + (right ? -1 : 1)) + zones.size()) % zones.size());
						}
					}
					default -> changed = false;
				}
			}
			case 16 -> {
				if (t.equals("have_item")) q.consume = !q.consume;
				else changed = false;
			}
			case 19 -> {
				PENDING.put(sp.getUUID(), new Pending("quest", q.id));
				sp.closeContainer();
				sp.sendSystemMessage(Lang.comp(lang, "msg.typeTitle", q.title(lang)));
				return;
			}
			case 21 -> q.optional = !q.optional;
			case 23 -> {
				if (shift) {
					q.rewards.clear();
				} else if (right) {
					if (!q.rewards.isEmpty()) q.rewards.remove(q.rewards.size() - 1);
				} else {
					ItemStack held = sp.getMainHandItem();
					if (held.isEmpty()) {
						sp.sendSystemMessage(Lang.comp(lang, "msg.holdItem"));
						changed = false;
					} else {
						Quest.Reward r = new Quest.Reward();
						r.item = String.valueOf(BuiltInRegistries.ITEM.getKey(held.getItem()));
						r.count = held.getCount();
						q.rewards.add(r);
					}
				}
			}
			case 40 -> {
				if (!shift) {
					sp.sendSystemMessage(Lang.comp(lang, "msg.shiftNeeded"));
					return;
				}
				raid().quests.quests.remove(q);
				raid().quests.save();
				go(Page.QUESTS);
				return;
			}
			case 49 -> {
				go(Page.QUESTS);
				changed = false;
			}
			default -> changed = false;
		}
		if (changed) raid().quests.save();
	}

	// ------------------------------------------------------------------ boilerplate

	@Override
	public ItemStack quickMoveStack(Player player, int index) {
		return ItemStack.EMPTY;
	}

	@Override
	public boolean stillValid(Player player) {
		return true;
	}
}
