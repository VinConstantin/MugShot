package dev.mugshot;

import dev.mugshot.net.FaceBroadcastPayload;
import dev.mugshot.net.FaceUploadPayload;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.PlayerLookup;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Common / server side. The server never looks at the image: it only checks the packet is sane
 * and relays it to the players who can currently see the sender.
 */
public class Mugshot implements ModInitializer {
	public static final String MOD_ID = "mugshot";
	public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

	/** Width and height in pixels of the face image that is sent and drawn on the head. */
	public static final int FACE_SIZE = 96;
	/** Hard cap for one JPEG frame. Must stay well below the 32767-byte serverbound packet limit. */
	public static final int MAX_JPEG_BYTES = 30_000;
	/** Server-side flood protection: at most one frame per player every 40 ms (25 fps). */
	private static final long MIN_FRAME_INTERVAL_MS = 40;

	private static final Map<UUID, Long> LAST_FRAME_TIME = new ConcurrentHashMap<>();

	public static Identifier id(String path) {
		return Identifier.fromNamespaceAndPath(MOD_ID, path);
	}

	@Override
	public void onInitialize() {
		PayloadTypeRegistry.serverboundPlay().register(FaceUploadPayload.TYPE, FaceUploadPayload.CODEC);
		PayloadTypeRegistry.clientboundPlay().register(FaceBroadcastPayload.TYPE, FaceBroadcastPayload.CODEC);

		ServerPlayNetworking.registerGlobalReceiver(FaceUploadPayload.TYPE, (payload, context) ->
			onFaceUpload(context.server(), context.player(), payload.jpeg()));

		ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
			ServerPlayer player = handler.getPlayer();
			LAST_FRAME_TIME.remove(player.getUUID());
			broadcastToAll(server, player, new FaceBroadcastPayload(player.getUUID(), new byte[0]));
		});

		LOGGER.info("Mugshot initialized");
	}

	private static void onFaceUpload(MinecraftServer server, ServerPlayer sender, byte[] jpeg) {
		FaceBroadcastPayload out = new FaceBroadcastPayload(sender.getUUID(), jpeg);

		if (jpeg.length == 0) {
			// Camera stopped: tell everyone, so nobody keeps an old frame around.
			LAST_FRAME_TIME.remove(sender.getUUID());
			broadcastToAll(server, sender, out);
			return;
		}

		if (!isJpeg(jpeg)) {
			return;
		}

		long now = System.currentTimeMillis();
		Long last = LAST_FRAME_TIME.get(sender.getUUID());
		if (last != null && now - last < MIN_FRAME_INTERVAL_MS) {
			return;
		}
		LAST_FRAME_TIME.put(sender.getUUID(), now);

		// Only players that actually have the sender loaded need the frame.
		for (ServerPlayer viewer : PlayerLookup.tracking(sender)) {
			if (viewer != sender && ServerPlayNetworking.canSend(viewer, FaceBroadcastPayload.TYPE)) {
				ServerPlayNetworking.send(viewer, out);
			}
		}
	}

	private static void broadcastToAll(MinecraftServer server, ServerPlayer except, FaceBroadcastPayload payload) {
		for (ServerPlayer viewer : PlayerLookup.all(server)) {
			if (viewer != except && ServerPlayNetworking.canSend(viewer, FaceBroadcastPayload.TYPE)) {
				ServerPlayNetworking.send(viewer, payload);
			}
		}
	}

	/** JPEG files start with FF D8 FF and end with FF D9. */
	private static boolean isJpeg(byte[] data) {
		int n = data.length;
		return n >= 4
			&& (data[0] & 0xFF) == 0xFF && (data[1] & 0xFF) == 0xD8 && (data[2] & 0xFF) == 0xFF
			&& (data[n - 2] & 0xFF) == 0xFF && (data[n - 1] & 0xFF) == 0xD9;
	}
}
