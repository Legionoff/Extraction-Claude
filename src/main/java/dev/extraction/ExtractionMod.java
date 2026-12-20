package dev.extraction;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Extraction Raid: Tarkov-style extraction raids with quests, categorized loot containers and evacuation zones, set up from an in-game menu. */
public class ExtractionMod implements ModInitializer {
	public static final String MOD_ID = "extraction_raid";
	public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

	@Override
	public void onInitialize() {
		Lang.load();

		PayloadTypeRegistry.serverboundPlay().register(OpenMenuPayload.TYPE, OpenMenuPayload.CODEC);
		ServerPlayNetworking.registerGlobalReceiver(OpenMenuPayload.TYPE, (payload, context) -> ExtractionMenu.open(context.player()));

		CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
				Cmds.register(dispatcher));

		ServerLifecycleEvents.SERVER_STARTED.register(Raid.INSTANCE::onStart);
		ServerLifecycleEvents.SERVER_STOPPING.register(server -> Raid.INSTANCE.onStop());
		ServerTickEvents.END_SERVER_TICK.register(server -> Raid.INSTANCE.tick());
		ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> Raid.INSTANCE.onDeath(entity, source));
		ServerPlayerEvents.AFTER_RESPAWN.register((oldPlayer, newPlayer, alive) -> Raid.INSTANCE.onRespawn(newPlayer));

		// text typed in chat while the menu waits for a name / title is not shown to the others
		ServerMessageEvents.ALLOW_CHAT_MESSAGE.register((message, sender, params) ->
				!ExtractionMenu.handleChat(sender, message.signedContent()));

		LOGGER.info("Extraction Raid loaded");
	}
}
