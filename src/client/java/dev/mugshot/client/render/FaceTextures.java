package dev.mugshot.client.render;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import dev.mugshot.Mugshot;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.ExternalTextureProvider;
import net.minecraft.client.renderer.texture.TextureResources;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import org.jspecify.annotations.Nullable;
import org.lwjgl.stb.STBImage;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

/**
 * One GPU texture per player that has a face. Updated in place every time a new frame arrives.
 * Everything here runs on the client (render) thread.
 */
public final class FaceTextures {
	/** A face that hasn't been updated for this long is hidden (normal skin shows again). */
	private static final long STALE_MS = 3000;
	/** ...and its texture is freed after this long. */
	private static final long RELEASE_MS = 30_000;

	private static final class Entry {
		final Identifier id;
		final TextureResources texture;
		long lastUpdate;

		Entry(Identifier id, TextureResources texture) {
			this.id = id;
			this.texture = texture;
		}
	}

	private static final Map<UUID, Entry> ENTRIES = new HashMap<>();

	private FaceTextures() {
	}

	/** Decodes a JPEG face frame and uploads it as this player's face texture. */
	public static void update(UUID player, byte[] jpeg) {
		ByteBuffer encoded = MemoryUtil.memAlloc(jpeg.length);
		ByteBuffer pixels = null;
		try (MemoryStack stack = MemoryStack.stackPush()) {
			encoded.put(jpeg).flip();
			IntBuffer w = stack.mallocInt(1);
			IntBuffer h = stack.mallocInt(1);
			IntBuffer comp = stack.mallocInt(1);
			pixels = STBImage.stbi_load_from_memory(encoded, w, h, comp, 4);
			if (pixels == null) {
				Mugshot.LOGGER.debug("[Mugshot] bad face image from {}: {}", player, STBImage.stbi_failure_reason());
				return;
			}
			if (w.get(0) != Mugshot.FACE_SIZE || h.get(0) != Mugshot.FACE_SIZE) {
				return;
			}

			Entry entry = ENTRIES.computeIfAbsent(player, FaceTextures::createEntry);
			try (NativeImage image = new NativeImage(Mugshot.FACE_SIZE, Mugshot.FACE_SIZE, false)) {
				// stb gives R,G,B,A bytes, which is exactly NativeImage's RGBA memory layout.
				MemoryUtil.memCopy(MemoryUtil.memAddress(pixels), image.getPointer(), (long) Mugshot.FACE_SIZE * Mugshot.FACE_SIZE * 4);
				image.writeToGpuTexture(RenderSystem.getDevice().createCommandEncoder(), entry.texture.texture());
			}
			entry.lastUpdate = System.currentTimeMillis();
		} finally {
			if (pixels != null) {
				STBImage.stbi_image_free(pixels);
			}
			MemoryUtil.memFree(encoded);
		}
	}

	private static Entry createEntry(UUID player) {
		GpuDevice device = RenderSystem.getDevice();
		GpuTexture texture = device.createTexture(() -> "Mugshot " + player, 5, GpuFormat.RGBA8_UNORM, Mugshot.FACE_SIZE, Mugshot.FACE_SIZE, 1, 1);
		GpuTextureView view = device.createTextureView(texture);
		GpuSampler sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
		TextureResources resources = new TextureResources(texture, view, sampler);
		Identifier id = Mugshot.id("face/" + player);
		Minecraft.getInstance().getTextureManager().registerProvider(id, new ExternalTextureProvider(resources));
		return new Entry(id, resources);
	}

	/** Texture to draw for this player's face, or null to show the normal skin. */
	public static @Nullable Identifier faceTexture(UUID player) {
		Entry e = ENTRIES.get(player);
		if (e == null || System.currentTimeMillis() - e.lastUpdate > STALE_MS) {
			return null;
		}
		return e.id;
	}

	/** Same, looked up by the entity id stored in the render state. */
	public static @Nullable Identifier faceTextureForEntity(int entityId) {
		if (ENTRIES.isEmpty()) {
			return null;
		}
		Minecraft mc = Minecraft.getInstance();
		if (mc.level == null) {
			return null;
		}
		Entity entity = mc.level.getEntity(entityId);
		return entity instanceof Player p ? faceTexture(p.getUUID()) : null;
	}

	public static void remove(UUID player) {
		Entry e = ENTRIES.remove(player);
		if (e != null) {
			release(e);
		}
	}

	public static void clearAll() {
		for (Entry e : ENTRIES.values()) {
			release(e);
		}
		ENTRIES.clear();
	}

	/** Frees textures of players that stopped sending a while ago. Call once per tick. */
	public static void tick() {
		long now = System.currentTimeMillis();
		Iterator<Entry> it = ENTRIES.values().iterator();
		while (it.hasNext()) {
			Entry e = it.next();
			if (now - e.lastUpdate > RELEASE_MS) {
				it.remove();
				release(e);
			}
		}
	}

	private static void release(Entry e) {
		Minecraft.getInstance().getTextureManager().release(e.id);
		e.texture.close();
	}
}
