package dev.mugshot.client;

import dev.mugshot.Mugshot;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import net.fabricmc.loader.api.FabricLoader;

/** Client settings, stored in {@code .minecraft/config/mugshot-client.properties}. */
public final class MugshotConfig {
	public static final double DEFAULT_ZOOM = 1.8;
	public static final double MIN_ZOOM = 0.6;
	public static final double MAX_ZOOM = 3.0;

	private static final Path FILE = FabricLoader.getInstance().getConfigDir().resolve("mugshot-client.properties");
	/** Settings of version 1.0.0, when the mod was called FaceCam. Read once if there is no new file yet. */
	private static final Path OLD_FILE = FILE.resolveSibling("facecam-client.properties");

	/** Whether your camera is on. Toggled in-game with the Mugshot key (default K). */
	public volatile boolean enabled = false;
	/** Which webcam to use: 0 = first camera, 1 = second, ... */
	public volatile int cameraIndex = 0;
	/** Windows capture backend: "auto", "dshow" or "msmf". */
	public volatile String cameraBackend = "auto";
	/** How many face frames per second to send (1-25). */
	public volatile int fps = 10;
	/** True = the crop follows your face. False = a fixed area of the camera picture is shown, face or not. */
	public volatile boolean faceCrop = true;
	/** How much area to keep, relative to the face box. Smaller = closer. 1.8 = whole head with some hair. */
	public volatile double zoom = DEFAULT_ZOOM;
	/** Moves the crop left/right as seen on screen, -1 to 1. */
	public volatile double panX = 0;
	/** Moves the crop up/down, -1 to 1 (positive = down). */
	public volatile double panY = 0;
	/** Turns the picture on the head, in degrees; positive = clockwise as seen on screen. */
	public volatile double rotation = 0;
	/** Turn the crop along when you tilt your head sideways, so your face stays upright. Only with {@link #faceCrop}. */
	public volatile boolean followTilt = false;
	/** Flip your face left/right. Off = others see you as a camera would (correct). */
	public volatile boolean mirror = false;
	/** Draw other players' faces. */
	public volatile boolean showFaces = true;
	/** JPEG quality 30-95. Higher = sharper but more network traffic. */
	public volatile int jpegQuality = 80;

	public static MugshotConfig load() {
		MugshotConfig c = new MugshotConfig();
		Path file = Files.isRegularFile(FILE) ? FILE : OLD_FILE;
		if (Files.isRegularFile(file)) {
			Properties p = new Properties();
			try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
				p.load(r);
				c.enabled = Boolean.parseBoolean(p.getProperty("enabled", String.valueOf(c.enabled)));
				c.cameraIndex = clamp(parseInt(p.getProperty("cameraIndex"), c.cameraIndex), 0, 16);
				c.cameraBackend = p.getProperty("cameraBackend", c.cameraBackend).trim().toLowerCase();
				c.fps = clamp(parseInt(p.getProperty("fps"), c.fps), 1, 25);
				c.faceCrop = Boolean.parseBoolean(p.getProperty("faceCrop", String.valueOf(c.faceCrop)));
				c.zoom = clamp(parseDouble(p.getProperty("zoom"), c.zoom), MIN_ZOOM, MAX_ZOOM);
				c.panX = clamp(parseDouble(p.getProperty("panX"), c.panX), -1, 1);
				c.panY = clamp(parseDouble(p.getProperty("panY"), c.panY), -1, 1);
				c.rotation = clamp(parseDouble(p.getProperty("rotation"), c.rotation), -180, 180);
				c.followTilt = Boolean.parseBoolean(p.getProperty("followTilt", String.valueOf(c.followTilt)));
				c.mirror = Boolean.parseBoolean(p.getProperty("mirror", String.valueOf(c.mirror)));
				c.showFaces = Boolean.parseBoolean(p.getProperty("showFaces", String.valueOf(c.showFaces)));
				c.jpegQuality = clamp(parseInt(p.getProperty("jpegQuality"), c.jpegQuality), 30, 95);
			} catch (IOException | IllegalArgumentException e) {
				Mugshot.LOGGER.warn("Could not read {}, using defaults", file, e);
			}
		}
		c.save(); // writes the file (with comments) on first start and normalizes values
		return c;
	}

	public void save() {
		String text = """
			# Mugshot client settings. Easier to change in game with Mod Menu.
			# Restart the game after editing this file by hand.
			# Camera on/off (also toggled in-game with the Mugshot key, default K)
			enabled=%s
			# Which webcam: 0 = first camera, 1 = second, ...
			cameraIndex=%d
			# Windows capture backend: auto, dshow or msmf
			cameraBackend=%s
			# Face frames per second sent to the server (1-25)
			fps=%d
			# true = follow your face, false = always show the same area of the camera picture
			faceCrop=%s
			# Area to keep: smaller = closer, 1.8 = whole head (0.6-3.0)
			zoom=%s
			# Move the crop: panX -1 (left) to 1 (right), panY -1 (up) to 1 (down)
			panX=%s
			panY=%s
			# Turn the picture, in degrees: -180 to 180, positive = clockwise
			rotation=%s
			# true = when you tilt your head sideways, turn the crop along so your face stays upright (needs faceCrop=true)
			followTilt=%s
			# Flip your face left/right
			mirror=%s
			# Show other players' faces
			showFaces=%s
			# JPEG quality (30-95)
			jpegQuality=%d
			""".formatted(enabled, cameraIndex, cameraBackend, fps, faceCrop, zoom, panX, panY, rotation, followTilt, mirror, showFaces, jpegQuality);
		try {
			Files.createDirectories(FILE.getParent());
			try (Writer w = Files.newBufferedWriter(FILE, StandardCharsets.UTF_8)) {
				w.write(text);
			}
		} catch (IOException e) {
			Mugshot.LOGGER.warn("Could not save {}", FILE, e);
		}
	}

	private static int parseInt(String s, int fallback) {
		try {
			return s == null ? fallback : Integer.parseInt(s.trim());
		} catch (NumberFormatException e) {
			return fallback;
		}
	}

	private static double parseDouble(String s, double fallback) {
		try {
			return s == null ? fallback : Double.parseDouble(s.trim());
		} catch (NumberFormatException e) {
			return fallback;
		}
	}

	private static double clamp(double v, double lo, double hi) {
		return Double.isNaN(v) ? lo : Math.max(lo, Math.min(hi, v));
	}

	private static int clamp(int v, int lo, int hi) {
		return Math.max(lo, Math.min(hi, v));
	}
}
