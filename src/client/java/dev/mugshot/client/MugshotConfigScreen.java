package dev.mugshot.client;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import dev.mugshot.Mugshot;
import dev.mugshot.client.camera.CameraList;
import dev.mugshot.client.camera.FaceCapture;
import dev.mugshot.net.FaceUploadPayload;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.DoubleConsumer;
import java.util.function.DoubleSupplier;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.GuiPipeline;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Checkbox;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryUtil;

/**
 * Mugshot settings with a live camera preview. The preview can be dragged to pan and scrolled to zoom.
 * Changes apply immediately and are saved when the screen closes.
 */
public class MugshotConfigScreen extends Screen {
	private static final int GAP = 10;
	private static final int PAD = 6;
	private static final int TOP = 24;
	private static final int ROW = 22;
	private static final int FOOTER = 28;
	private static final int FACE_PREVIEW = 40;
	/** Height of a line of text above a control. */
	private static final int CAPTION = 12;

	private static final int PANEL = 0x70000000;
	private static final int WHITE = 0xFFFFFFFF;
	private static final int GRAY = 0xFFA8A8A8;
	private static final int GREEN = 0xFF55FF55;
	private static final int YELLOW = 0xFFFFD24A;

	private static final Identifier HELMET = Identifier.withDefaultNamespace("textures/entity/equipment/humanoid/iron.png");

	/** Draws an iron helmet over the previews. Only a visual aid, so it isn't saved, but it stays on until the game closes. */
	private static boolean showHelmet;

	private enum Tab { POSITION, CAMERA }

	private final @Nullable Screen parent;
	private final MugshotConfig config = MugshotClient.config();
	private final FaceCapture capture = MugshotClient.capture();
	private final List<ValueSlider> sliders = new ArrayList<>();
	private Tab tab = Tab.POSITION;

	private CompletableFuture<List<String>> cameraNames = CompletableFuture.completedFuture(List.of());
	private boolean cameraNamesShown;

	private int leftX, leftWidth, rightX, rightWidth, bottom;
	/** Where the camera picture is on screen right now. */
	private int viewX, viewY, viewW, viewH;
	private boolean draggingView;

	private FaceCapture.@Nullable Preview shown;
	private final PreviewTexture cameraTexture = new PreviewTexture();
	private final PreviewTexture faceTexture = new PreviewTexture();

	public MugshotConfigScreen(@Nullable Screen parent) {
		super(Component.translatable("mugshot.config.title"));
		this.parent = parent;
	}

	@Override
	public void added() {
		super.added();
		capture.setPreviewWanted(true);
		cameraNames = CameraList.load();
		cameraNamesShown = false;
	}

	@Override
	public void removed() {
		super.removed();
		capture.setPreviewWanted(false);
		config.save();
		shown = null;
		cameraTexture.close();
		faceTexture.close();
	}

	@Override
	public void onClose() {
		minecraft.gui.setScreen(parent);
	}

	@Override
	protected void init() {
		int total = Math.min(width - 20, 560);
		leftWidth = (total - GAP) * 54 / 100;
		rightWidth = total - GAP - leftWidth;
		leftX = (width - total) / 2;
		rightX = leftX + leftWidth + GAP;
		bottom = height - FOOTER;
		sliders.clear();

		int half = rightWidth / 2;
		addRenderableWidget(new ChoiceButton(rightX, TOP, half, Component.translatable("mugshot.config.tab.position"),
			tab == Tab.POSITION, () -> showTab(Tab.POSITION)));
		addRenderableWidget(new ChoiceButton(rightX + half, TOP, rightWidth - half, Component.translatable("mugshot.config.tab.camera"),
			tab == Tab.CAMERA, () -> showTab(Tab.CAMERA)));

		int x = rightX + PAD;
		int y = TOP + 20 + PAD;
		int w = rightWidth - 2 * PAD;
		if (tab == Tab.POSITION) {
			initPosition(x, y, w);
		} else {
			initCamera(x, y, w);
		}

		addRenderableWidget(Button.builder(Component.translatable(config.enabled ? "mugshot.config.turn_off" : "mugshot.config.turn_on"), button -> {
			MugshotClient.setEnabled(!config.enabled);
			rebuildWidgets();
		}).bounds(leftX, height - 24, leftWidth, 20).build());
		addRenderableWidget(Button.builder(Component.translatable("gui.done"), button -> onClose())
			.bounds(rightX, height - 24, rightWidth, 20).build());
	}

	private void showTab(Tab newTab) {
		tab = newTab;
		rebuildWidgets();
	}

	private void initPosition(int x, int y, int w) {
		int half = w / 2;
		ChoiceButton follow = new ChoiceButton(x, y, half, Component.translatable("mugshot.config.face_crop.follow"), config.faceCrop, () -> setFaceCrop(true));
		follow.setTooltip(tooltip("mugshot.config.face_crop.follow.tooltip"));
		addRenderableWidget(follow);
		ChoiceButton fixed = new ChoiceButton(x + half, y, w - half, Component.translatable("mugshot.config.face_crop.fixed"), !config.faceCrop, () -> setFaceCrop(false));
		fixed.setTooltip(tooltip("mugshot.config.face_crop.fixed.tooltip"));
		addRenderableWidget(fixed);
		y += ROW + 2;

		addSlider(new ValueSlider(x, y, w, "mugshot.config.zoom", 100, this::minMagnification, () -> MugshotConfig.DEFAULT_ZOOM / MugshotConfig.MIN_ZOOM,
			this::magnification, this::setMagnification));
		y += ROW;
		ValueSlider rotation = new ValueSlider(x, y, w, "mugshot.config.rotation", 1, () -> -180, () -> 180, () -> config.rotation, v -> config.rotation = v);
		rotation.setTooltip(tooltip("mugshot.config.rotation.tooltip"));
		addSlider(rotation);
		y += ROW;
		int panWidth = (w - 2) / 2;
		addSlider(new ValueSlider(x, y, panWidth, "mugshot.config.pan_x", 100, () -> -1, () -> 1, () -> config.panX, v -> config.panX = v));
		addSlider(new ValueSlider(x + w - panWidth, y, panWidth, "mugshot.config.pan_y", 100, () -> -1, () -> 1, () -> config.panY, v -> config.panY = v));
		y += ROW;

		if (config.faceCrop) {
			addRenderableWidget(CycleButton.onOffBuilder(config.followTilt)
				.withTooltip(v -> tooltip("mugshot.config.follow_tilt.tooltip"))
				.create(x, y, w, 20, Component.translatable("mugshot.config.follow_tilt"), (button, on) -> config.followTilt = on));
		}

		addRenderableWidget(Checkbox.builder(Component.translatable("mugshot.config.helmet"), font)
			.pos(x, bottom - PAD - 20 - 20)
			.maxWidth(w)
			.selected(showHelmet)
			.tooltip(tooltip("mugshot.config.helmet.tooltip"))
			.onValueChange((box, on) -> showHelmet = on)
			.build());
		addRenderableWidget(Button.builder(Component.translatable("mugshot.config.reset"), button -> {
			config.zoom = MugshotConfig.DEFAULT_ZOOM;
			config.panX = 0;
			config.panY = 0;
			config.rotation = 0;
			syncSliders();
		}).bounds(x, bottom - PAD - 20, w, 20).build());
	}

	private void setFaceCrop(boolean follow) {
		config.faceCrop = follow;
		rebuildWidgets();
	}

	private void initCamera(int x, int y, int w) {
		List<String> names = cameraNames.getNow(List.of());
		List<Integer> cameras = new ArrayList<>();
		// Without names (not on Windows, or none found) offer the first few numbers.
		for (int i = 0; i < (names.isEmpty() ? 4 : names.size()); i++) {
			cameras.add(i);
		}
		if (!cameras.contains(config.cameraIndex)) {
			cameras.add(config.cameraIndex);
		}
		addRenderableWidget(CycleButton.<Integer>builder(i -> cameraName(names, i), config.cameraIndex)
			.withValues(cameras)
			.withTooltip(i -> Tooltip.create(cameraName(names, i)))
			.displayOnlyValue()
			.create(x, y + CAPTION, w, 20, Component.translatable("mugshot.config.camera"), (button, i) -> config.cameraIndex = i));

		addRenderableWidget(CycleButton.onOffBuilder(config.mirror)
			.create(x, y + CAPTION + ROW + 8, w, 20, Component.translatable("mugshot.config.mirror"), (button, on) -> config.mirror = on));
	}

	private void addSlider(ValueSlider slider) {
		sliders.add(addRenderableWidget(slider));
	}

	private void syncSliders() {
		sliders.forEach(ValueSlider::sync);
	}

	private static Tooltip tooltip(String key) {
		return Tooltip.create(Component.translatable(key));
	}

	private static Component cameraName(List<String> names, int index) {
		if (index < names.size()) {
			// Two cameras of the same model would otherwise look identical.
			String name = names.get(index);
			boolean unique = names.indexOf(name) == names.lastIndexOf(name);
			return Component.literal(unique ? name : name + " (" + (index + 1) + ")");
		}
		return Component.translatable(names.isEmpty() ? "mugshot.config.camera.number" : "mugshot.config.camera.missing", index + 1);
	}

	/** Zoom as shown to the user: 1 = default, bigger = closer. The config stores the size of the kept area instead. */
	private double magnification() {
		return MugshotConfig.DEFAULT_ZOOM / config.zoom;
	}

	private void setMagnification(double m) {
		double clamped = Math.max(minMagnification(), Math.min(MugshotConfig.DEFAULT_ZOOM / MugshotConfig.MIN_ZOOM, m));
		config.zoom = MugshotConfig.DEFAULT_ZOOM / clamped;
	}

	/** The fixed crop already shows the full picture height at 100%. */
	private double minMagnification() {
		return config.faceCrop ? MugshotConfig.DEFAULT_ZOOM / MugshotConfig.MAX_ZOOM : 1.0;
	}

	@Override
	public void tick() {
		super.tick();
		if (!cameraNamesShown && cameraNames.isDone()) {
			cameraNamesShown = true;
			if (tab == Tab.CAMERA) {
				rebuildWidgets();
			}
		}
		FaceCapture.Preview preview = config.enabled ? capture.preview() : null;
		if (preview != null && preview != shown) {
			cameraTexture.upload(preview.rgba(), preview.width(), preview.height());
			if (preview.face() != null) {
				faceTexture.upload(preview.face(), Mugshot.FACE_SIZE, Mugshot.FACE_SIZE);
			}
		}
		shown = preview;
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics) {
		graphics.fill(leftX, TOP, leftX + leftWidth, bottom, PANEL);
		graphics.fill(rightX, TOP + 20, rightX + rightWidth, bottom, PANEL);
		super.extractRenderState(graphics);
		graphics.centeredText(font, title, width / 2, 9, WHITE);

		if (tab == Tab.CAMERA) {
			int x = rightX + PAD;
			int y = TOP + 20 + PAD;
			graphics.text(font, Component.translatable("mugshot.config.camera"), x, y + 1, GRAY);
			graphics.textWithWordWrap(font, Component.translatable("mugshot.config.mirror.info"), x, y + CAPTION + 2 * ROW + 10, rightWidth - 2 * PAD, GRAY);
		}

		// The camera picture, as big as it fits, with the head image and the status below.
		FaceCapture.Preview p = config.enabled ? shown : null;
		double aspect = p != null ? (double) p.width() / p.height() : 4.0 / 3.0;
		int maxWidth = leftWidth - 2 * PAD;
		int maxHeight = bottom - TOP - FACE_PREVIEW - 3 * PAD;
		viewW = (int) Math.min(maxWidth, maxHeight * aspect);
		viewH = (int) (viewW / aspect);
		viewX = leftX + (leftWidth - viewW) / 2;
		viewY = TOP + PAD;
		int faceX = leftX + PAD;
		int faceY = bottom - PAD - FACE_PREVIEW;

		graphics.fill(viewX, viewY, viewX + viewW, viewY + viewH, 0xFF000000);
		graphics.fill(faceX, faceY, faceX + FACE_PREVIEW, faceY + FACE_PREVIEW, 0xFF000000);

		FaceCapture.Crop crop = p == null ? null : p.crop();
		if (p != null) {
			boolean mirror = config.mirror;
			cameraTexture.draw(graphics, viewX, viewY, viewW, viewH, mirror);
			if (crop != null) {
				float scale = (float) viewW / p.width();
				float centerX = (float) crop.centerX() * scale;
				int side = (int) Math.round(crop.side() * scale);
				graphics.enableScissor(viewX, viewY, viewX + viewW, viewY + viewH);
				graphics.pose().pushMatrix();
				graphics.pose().translate(viewX + (mirror ? viewW - centerX : centerX), viewY + (float) crop.centerY() * scale);
				graphics.pose().rotate((float) (mirror ? -crop.angle() : crop.angle()));
				graphics.pose().translate(-side / 2.0F, -side / 2.0F);
				graphics.outline(0, 0, side, side, GREEN);
				if (showHelmet) {
					drawHelmet(graphics, 0, 0, side, 0xA0FFFFFF); // see-through, so your face stays visible
				}
				graphics.pose().popMatrix();
				graphics.disableScissor();
				// Already mirrored: this is exactly the image that goes on the head. Leave room for the helmet around it.
				int inset = showHelmet ? FACE_PREVIEW / 10 : 0;
				int faceSize = FACE_PREVIEW - 2 * inset;
				faceTexture.draw(graphics, faceX + inset, faceY + inset, faceSize, faceSize, false);
				if (showHelmet) {
					drawHelmet(graphics, faceX + inset, faceY + inset, faceSize, WHITE);
				}
			}
		} else {
			graphics.centeredText(font, Component.translatable(config.enabled ? "mugshot.config.starting" : "mugshot.config.off"),
				viewX + viewW / 2, viewY + viewH / 2 - 4, GRAY);
		}
		extractStatus(graphics, crop != null, faceX + FACE_PREVIEW + PAD, faceY);
	}

	/** The front of the helmet as it sits on a face of the given size: 1 pixel bigger than the 8x8 pixel face on every side. */
	private static void drawHelmet(GuiGraphicsExtractor graphics, int faceX, int faceY, int faceSize, int color) {
		graphics.pose().pushMatrix();
		graphics.pose().translate(faceX, faceY);
		graphics.pose().scale(faceSize / 8.0F, faceSize / 8.0F);
		graphics.blit(GuiPipeline.TEXTURED, HELMET, -1, -1, 8, 8, 10, 10, 8, 8, 64, 32, color);
		graphics.pose().popMatrix();
	}

	/** A colored dot with what is going on right now, most importantly whether other players see you. */
	private void extractStatus(GuiGraphicsExtractor graphics, boolean onHead, int x, int y) {
		int color;
		Component text;
		if (!config.enabled) {
			color = GRAY;
			text = Component.translatable("mugshot.config.status.off");
		} else if (!onHead) {
			color = YELLOW;
			String status = capture.status().replaceFirst("^Mugshot: ", "");
			text = Component.literal(status.isEmpty() ? "" : Character.toUpperCase(status.charAt(0)) + status.substring(1));
		} else if (minecraft.getConnection() == null) {
			color = GREEN;
			text = Component.translatable("mugshot.config.status.preview");
		} else if (ClientPlayNetworking.canSend(FaceUploadPayload.TYPE)) {
			color = GREEN;
			text = Component.translatable("mugshot.config.status.live");
		} else {
			color = YELLOW;
			text = Component.translatable("mugshot.config.status.no_server");
		}
		int textWidth = leftX + leftWidth - PAD - x - 9;
		graphics.fill(x, y + 2, x + 5, y + 7, color);
		graphics.textWithWordWrap(font, text, x + 9, y, textWidth, WHITE);
		if (onHead && tab == Tab.POSITION) {
			Component hint = Component.translatable("mugshot.config.drag_hint");
			int hintY = y + font.split(text, textWidth).size() * 9 + 3;
			if (hintY + font.split(hint, textWidth).size() * 9 <= bottom) {
				graphics.textWithWordWrap(font, hint, x + 9, hintY, textWidth, GRAY);
			}
		}
	}

	private boolean overView(double x, double y) {
		return shown != null && x >= viewX && x < viewX + viewW && y >= viewY && y < viewY + viewH;
	}

	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
		if (event.isLeftMouse() && overView(event.x(), event.y())) {
			draggingView = true;
			return true;
		}
		return super.mouseClicked(event, doubleClick);
	}

	@Override
	public boolean mouseReleased(MouseButtonEvent event) {
		draggingView = false;
		return super.mouseReleased(event);
	}

	@Override
	public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
		FaceCapture.Preview p = shown;
		FaceCapture.Crop crop = p == null ? null : p.crop();
		if (!draggingView || crop == null) {
			return super.mouseDragged(event, dx, dy);
		}
		// The green frame follows the mouse; this is the inverse of the pan math in FaceCapture.
		double scale = (double) p.width() / viewW;
		double tilt = config.mirror ? -crop.tilt() : crop.tilt();
		double cos = Math.cos(tilt), sin = Math.sin(tilt);
		config.panX = pan(config.panX, (dx * cos + dy * sin) * scale, crop.side(), p.width());
		config.panY = pan(config.panY, (dy * cos - dx * sin) * scale, crop.side(), p.height());
		syncSliders();
		return true;
	}

	/** New pan value after moving the crop by {@code move}; everything in pixels of the preview picture. */
	private double pan(double old, double move, double cropSide, int pictureSize) {
		double fullPan = config.faceCrop ? cropSide / 2 : (pictureSize - cropSide) / 2;
		return fullPan < 0.5 ? old : Math.max(-1, Math.min(1, old + move / fullPan));
	}

	@Override
	public boolean mouseScrolled(double x, double y, double scrollX, double scrollY) {
		if (overView(x, y)) {
			setMagnification(magnification() * Math.pow(1.1, scrollY));
			syncSliders();
			return true;
		}
		return super.mouseScrolled(x, y, scrollX, scrollY);
	}

	/** A picture on this screen that is replaced all the time. */
	private static final class PreviewTexture {
		private int width, height;
		private @Nullable GpuTexture texture;
		private @Nullable GpuTextureView view;
		private @Nullable GpuSampler sampler;

		void upload(byte[] rgba, int newWidth, int newHeight) {
			GpuDevice device = RenderSystem.getDevice();
			if (texture == null || width != newWidth || height != newHeight) {
				close();
				width = newWidth;
				height = newHeight;
				texture = device.createTexture(() -> "Mugshot preview", 5, GpuFormat.RGBA8_UNORM, width, height, 1, 1);
				view = device.createTextureView(texture);
				sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
			}
			try (NativeImage image = new NativeImage(width, height, false)) {
				MemoryUtil.memByteBuffer(image.getPointer(), rgba.length).put(rgba);
				image.writeToGpuTexture(device.createCommandEncoder(), texture);
			}
		}

		void draw(GuiGraphicsExtractor graphics, int x, int y, int w, int h, boolean mirror) {
			if (view != null) {
				graphics.blit(view, sampler, x, y, x + w, y + h, mirror ? 1 : 0, mirror ? 0 : 1, 0, 1);
			}
		}

		void close() {
			if (view != null) {
				view.close();
				view = null;
			}
			if (texture != null) {
				texture.close();
				texture = null;
			}
		}
	}

	/** One of several options next to each other (tabs, crop mode); the chosen one is highlighted. */
	private static final class ChoiceButton extends Button {
		private final boolean selected;

		ChoiceButton(int x, int y, int width, Component text, boolean selected, Runnable onChoose) {
			super(x, y, width, 20, text, button -> {
				if (!selected) {
					onChoose.run();
				}
			}, DEFAULT_NARRATION);
			this.selected = selected;
		}

		@Override
		protected void extractContents(GuiGraphicsExtractor graphics) {
			int x = getX(), y = getY(), right = x + getWidth(), end = y + getHeight();
			graphics.fill(x, y, right, end, selected ? 0xB0305A30 : (isHovered || isFocused()) ? 0x90606060 : 0x90202020);
			if (selected) {
				graphics.fill(x, end - 2, right, end, GREEN);
			}
			if (isFocused()) {
				graphics.outline(x, y, getWidth(), getHeight(), WHITE);
			}
			graphics.centeredText(net.minecraft.client.Minecraft.getInstance().font, getMessage(), x + getWidth() / 2, y + 6, selected ? WHITE : GRAY);
		}
	}

	/** A slider over a numeric setting that moves in whole displayed units (percent or degrees). */
	private static final class ValueSlider extends AbstractSliderButton {
		private final String key;
		/** Displayed number = setting * unitsPerValue. */
		private final double unitsPerValue;
		private final DoubleSupplier min;
		private final DoubleSupplier max;
		private final DoubleSupplier getter;
		private final DoubleConsumer setter;

		ValueSlider(int x, int y, int width, String key, double unitsPerValue, DoubleSupplier min, DoubleSupplier max, DoubleSupplier getter, DoubleConsumer setter) {
			super(x, y, width, 20, Component.empty(), 0);
			this.key = key;
			this.unitsPerValue = unitsPerValue;
			this.min = min;
			this.max = max;
			this.getter = getter;
			this.setter = setter;
			sync();
		}

		/** Takes over a value that was changed elsewhere (dragging, scrolling, reset, crop mode). */
		void sync() {
			double lo = min.getAsDouble();
			value = Math.max(0, Math.min(1, (getter.getAsDouble() - lo) / (max.getAsDouble() - lo)));
			updateMessage();
		}

		private double current() {
			double lo = min.getAsDouble();
			// Whole units, so 0 and 100% are easy to hit.
			return Math.round((lo + value * (max.getAsDouble() - lo)) * unitsPerValue) / unitsPerValue;
		}

		/** One notch = one unit; dragging alone is too coarse for that on a small slider. */
		@Override
		public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
			if (!isMouseOver(mouseX, mouseY) || scrollY == 0) {
				return false;
			}
			double next = current() + Math.signum(scrollY) / unitsPerValue;
			setter.accept(Math.max(min.getAsDouble(), Math.min(max.getAsDouble(), next)));
			sync();
			return true;
		}

		@Override
		protected void updateMessage() {
			setMessage(Component.translatable(key, Math.round(current() * unitsPerValue)));
		}

		@Override
		protected void applyValue() {
			setter.accept(current());
		}
	}
}
