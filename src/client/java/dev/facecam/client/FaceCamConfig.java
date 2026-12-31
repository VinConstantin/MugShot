package dev.facecam.client;

import dev.facecam.FaceCam;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import net.fabricmc.loader.api.FabricLoader;

/** Client settings, stored in {@code .minecraft/config/facecam-client.properties}. */
public final class FaceCamConfig {
	private static final Path FILE = FabricLoader.getInstance().getConfigDir().resolve("facecam-client.properties");

	/** Whether your camera is on. Toggled in-game with the FaceCam key (default K). */
	public volatile boolean enabled = false;
	/** Which webcam to use: 0 = first camera, 1 = second, ... */
	public volatile int cameraIndex = 0;
	/** Windows capture backend: "auto", "dshow" or "msmf". */
	public volatile String cameraBackend = "auto";
	/** How many face frames per second to send (1-25). */
	public volatile int fps = 10;
	/** How much area around the detected face to keep. 1.0 = tight face box, 1.8 = whole head with some hair. */
	public volatile double zoom = 1.8;
	/** Flip your face left/right. Off = others see you as a camera would (correct). */
	public volatile boolean mirror = false;
	/** Draw other players' faces. */
	public volatile boolean showFaces = true;
	/** JPEG quality 30-95. Higher = sharper but more network traffic. */
	public volatile int jpegQuality = 80;

	public static FaceCamConfig load() {
		FaceCamConfig c = new FaceCamConfig();
		if (Files.isRegularFile(FILE)) {
			Properties p = new Properties();
			try (Reader r = Files.newBufferedReader(FILE, StandardCharsets.UTF_8)) {
				p.load(r);
				c.enabled = Boolean.parseBoolean(p.getProperty("enabled", String.valueOf(c.enabled)));
				c.cameraIndex = clamp(parseInt(p.getProperty("cameraIndex"), c.cameraIndex), 0, 16);
				c.cameraBackend = p.getProperty("cameraBackend", c.cameraBackend).trim().toLowerCase();
				c.fps = clamp(parseInt(p.getProperty("fps"), c.fps), 1, 25);
				c.zoom = Math.max(1.0, Math.min(3.0, parseDouble(p.getProperty("zoom"), c.zoom)));
				c.mirror = Boolean.parseBoolean(p.getProperty("mirror", String.valueOf(c.mirror)));
				c.showFaces = Boolean.parseBoolean(p.getProperty("showFaces", String.valueOf(c.showFaces)));
				c.jpegQuality = clamp(parseInt(p.getProperty("jpegQuality"), c.jpegQuality), 30, 95);
			} catch (IOException | IllegalArgumentException e) {
				FaceCam.LOGGER.warn("Could not read {}, using defaults", FILE, e);
			}
		}
		c.save(); // writes the file (with comments) on first start and normalizes values
		return c;
	}

	public void save() {
		String text = """
			# FaceCam client settings. Restart the game after editing this file by hand.
			# Camera on/off (also toggled in-game with the FaceCam key, default K)
			enabled=%s
			# Which webcam: 0 = first camera, 1 = second, ...
			cameraIndex=%d
			# Windows capture backend: auto, dshow or msmf
			cameraBackend=%s
			# Face frames per second sent to the server (1-25)
			fps=%d
			# Area kept around the face: 1.0 = tight, 1.8 = whole head (1.0-3.0)
			zoom=%s
			# Flip your face left/right
			mirror=%s
			# Show other players' faces
			showFaces=%s
			# JPEG quality (30-95)
			jpegQuality=%d
			""".formatted(enabled, cameraIndex, cameraBackend, fps, zoom, mirror, showFaces, jpegQuality);
		try {
			Files.createDirectories(FILE.getParent());
			try (Writer w = Files.newBufferedWriter(FILE, StandardCharsets.UTF_8)) {
				w.write(text);
			}
		} catch (IOException e) {
			FaceCam.LOGGER.warn("Could not save {}", FILE, e);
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

	private static int clamp(int v, int lo, int hi) {
		return Math.max(lo, Math.min(hi, v));
	}
}
