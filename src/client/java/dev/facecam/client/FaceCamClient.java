package dev.facecam.client;

import com.mojang.blaze3d.platform.InputConstants;
import dev.facecam.client.camera.FaceCapture;
import dev.facecam.client.render.FaceLayer;
import dev.facecam.client.render.FaceTextures;
import dev.facecam.net.FaceBroadcastPayload;
import dev.facecam.net.FaceUploadPayload;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.LivingEntityRenderLayerRegistrationCallback;
import net.minecraft.client.CameraType;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.renderer.entity.player.AvatarRenderer;
import net.minecraft.network.chat.Component;

public class FaceCamClient implements ClientModInitializer {
	private static final boolean DEBUG_FRONT_VIEW = Boolean.getBoolean("facecam.debugFrontView");

	private static int debugTicks;

	private static FaceCamConfig config;
	private static FaceCapture capture;
	private static KeyMapping toggleKey;

	/** Last frame number we sent/applied, so every frame is used once. */
	private static long lastFrameSeq = -1;
	/** True while others are currently being shown our face (so we know to send a "stopped" packet). */
	private static boolean sharing;
	private static int lastStatusVersion;

	public static FaceCamConfig config() {
		return config;
	}

	@Override
	public void onInitializeClient() {
		config = FaceCamConfig.load();
		capture = new FaceCapture(config);

		toggleKey = KeyMappingHelper.registerKeyMapping(
			new KeyMapping("key.facecam.toggle", InputConstants.KEY_K, KeyMapping.Category.MULTIPLAYER));

		LivingEntityRenderLayerRegistrationCallback.EVENT.register((entityType, renderer, helper, context) -> {
			if (renderer instanceof AvatarRenderer<?> avatarRenderer) {
				helper.register(new FaceLayer(avatarRenderer));
			}
		});

		ClientPlayNetworking.registerGlobalReceiver(FaceBroadcastPayload.TYPE, (payload, context) ->
			context.client().execute(() -> {
				if (payload.jpeg().length == 0) {
					FaceTextures.remove(payload.player());
				} else {
					FaceTextures.update(payload.player(), payload.jpeg());
				}
			}));

		ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> {
			sharing = false;
			lastFrameSeq = -1;
		});
		ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> client.execute(() -> {
			FaceTextures.clearAll();
			sharing = false;
		}));

		ClientTickEvents.END_CLIENT_TICK.register(FaceCamClient::tick);
		ClientLifecycleEvents.CLIENT_STOPPING.register(client -> capture.stop());

		if (config.enabled) {
			capture.start();
		}
	}

	private static void tick(Minecraft mc) {
		while (toggleKey.consumeClick()) {
			config.enabled = !config.enabled;
			config.save();
			if (config.enabled) {
				capture.start();
				message(mc, "FaceCam: camera ON");
			} else {
				capture.stop();
				message(mc, "FaceCam: camera OFF");
			}
		}

		if (capture.statusVersion() != lastStatusVersion) {
			lastStatusVersion = capture.statusVersion();
			if (config.enabled) {
				message(mc, capture.status());
			}
		}

		FaceTextures.tick();

		if (mc.player == null || mc.getConnection() == null) {
			return;
		}

		// Developer testing only (-Dfacecam.debugFrontView=true): keep the camera looking at your own face.
		if (DEBUG_FRONT_VIEW) {
			if (mc.options.getCameraType() != CameraType.THIRD_PERSON_FRONT) {
				mc.options.setCameraType(CameraType.THIRD_PERSON_FRONT);
			}
			// ...and save an F2-style screenshot every 10 seconds while a face is showing.
			if (sharing && ++debugTicks % 200 == 100) {
				Screenshot.grab(mc, false);
			}
		}

		FaceCapture.Frame frame = config.enabled && capture.isRunning() ? capture.latestFrame() : null;
		boolean serverHasMod = ClientPlayNetworking.canSend(FaceUploadPayload.TYPE);

		if (frame == null) {
			if (sharing) {
				// Camera off or face lost: everyone goes back to the normal skin.
				sharing = false;
				FaceTextures.remove(mc.player.getUUID());
				if (serverHasMod) {
					ClientPlayNetworking.send(new FaceUploadPayload(new byte[0]));
				}
			}
			return;
		}

		if (frame.seq() == lastFrameSeq) {
			return;
		}
		lastFrameSeq = frame.seq();
		sharing = true;

		// Show it on our own model right away (F5 / inventory), without waiting for the server.
		FaceTextures.update(mc.player.getUUID(), frame.jpeg());
		if (serverHasMod) {
			ClientPlayNetworking.send(new FaceUploadPayload(frame.jpeg()));
		}
	}

	private static void message(Minecraft mc, String text) {
		if (mc.player != null && !text.isEmpty()) {
			mc.player.sendOverlayMessage(Component.literal(text));
		}
	}
}
