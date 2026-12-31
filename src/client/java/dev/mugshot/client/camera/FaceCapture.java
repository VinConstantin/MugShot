package dev.mugshot.client.camera;

import dev.mugshot.Mugshot;
import dev.mugshot.client.MugshotConfig;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Locale;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfByte;
import org.opencv.core.MatOfInt;

import org.opencv.core.Point;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgcodecs.Imgcodecs;
import org.opencv.imgproc.Imgproc;
import org.opencv.objdetect.FaceDetectorYN;
import org.opencv.videoio.VideoCapture;
import org.opencv.videoio.Videoio;
import org.jspecify.annotations.Nullable;

/**
 * Background thread: reads the webcam, finds the biggest face with OpenCV's YuNet detector,
 * crops a square around it, scales it to {@link Mugshot#FACE_SIZE} and JPEG-encodes it.
 * The game thread picks up the newest frame with {@link #latestFrame()}.
 */
public final class FaceCapture {
	/** A finished face image. {@code seq} increases with every new frame. */
	public record Frame(byte[] jpeg, long seq) {
	}

	/**
	 * The whole camera picture, downscaled, for the settings screen, and the finished face image
	 * ({@link Mugshot#FACE_SIZE} square). Both are tightly packed RGBA. The crop is in pixels of the (unmirrored)
	 * downscaled picture; face and crop are null while there is nothing to show on the head.
	 */
	public record Preview(byte[] rgba, int width, int height, byte @Nullable [] face, @Nullable Crop crop) {
	}

	/**
	 * A square part of the camera picture, turned around its center.
	 * Angles are in radians, positive = clockwise in the picture. {@code tilt} is the part of {@code angle} that
	 * comes from the player tilting their head.
	 */
	public record Crop(double centerX, double centerY, double side, double angle, double tilt) {
		Crop scaled(double f) {
			return new Crop(centerX * f, centerY * f, side * f, angle, tilt);
		}
	}

	private static final String LOOKING = "Mugshot: camera on, looking for your face...";
	private static final String FACE_LOST = "Mugshot: can't see your face";
	private static final int PREVIEW_WIDTH = 320;
	private static final String MODEL_RESOURCE = "/mugshot/face_detection_yunet_2023mar.onnx";
	/** Frames are downscaled to this width before detection (speed); the crop uses the full-resolution frame. */
	private static final int DETECT_WIDTH = 320;
	/** How long the last face position is kept when the detector briefly loses the face. */
	private static final long FACE_LOST_GRACE_MS = 1500;

	private static boolean openCvLoaded;
	private static @Nullable Throwable openCvError;
	private static @Nullable Path modelFile;

	private final MugshotConfig config;
	/** The current worker thread; a worker keeps going only while it is still this thread. */
	private volatile @Nullable Thread thread;
	/** The worker before that, which may still be closing the camera. */
	private @Nullable Thread previous;

	private volatile @Nullable Frame latest;
	private volatile @Nullable Preview preview;
	private volatile boolean previewWanted;
	private volatile String status = "";
	private volatile int statusVersion;
	private long seq;

	public FaceCapture(MugshotConfig config) {
		this.config = config;
	}

	public synchronized void start() {
		if (thread != null) {
			return;
		}
		latest = null;
		preview = null;
		Thread closing = previous;
		Thread t = new Thread(() -> {
			// The camera can only be opened again once the last worker has let go of it.
			join(closing);
			run();
		}, "Mugshot camera");
		t.setDaemon(true);
		thread = t;
		t.start();
	}

	/** Stops capturing. Returns right away; the worker closes the camera in the background. */
	public synchronized void stop() {
		if (thread != null) {
			previous = thread;
		}
		thread = null;
		latest = null;
		preview = null;
	}

	/** Stops capturing and waits for the camera to close, for when the game exits. */
	public void stopAndWait() {
		stop();
		Thread t;
		synchronized (this) {
			t = previous;
		}
		// Joined outside the lock: the worker takes the lock when it finishes.
		join(t);
	}

	private static void join(@Nullable Thread t) {
		if (t != null) {
			try {
				t.join(5000);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		}
	}

	public boolean isRunning() {
		return thread != null;
	}

	/** True while the calling worker thread is still the wanted one (false after stop()). */
	private boolean active() {
		return thread == Thread.currentThread();
	}

	/** Newest face image, or {@code null} while no face is visible / camera not ready. */
	public @Nullable Frame latestFrame() {
		return latest;
	}

	/** The settings screen turns this on while it is open; otherwise no preview pictures are made. */
	public void setPreviewWanted(boolean wanted) {
		previewWanted = wanted;
		if (!wanted) {
			preview = null;
		}
	}

	/** Newest whole camera picture, or {@code null} while the camera isn't delivering any. */
	public @Nullable Preview preview() {
		return preview;
	}

	public String status() {
		return status;
	}

	public int statusVersion() {
		return statusVersion;
	}

	private void setStatus(String s) {
		if (!s.equals(status)) {
			status = s;
			statusVersion++;
			Mugshot.LOGGER.info("[Mugshot] {}", s);
		}
	}

	private void run() {
		try {
			if (!ensureOpenCv()) {
				setStatus("Mugshot: OpenCV failed to load (" + openCvError + ")");
				return;
			}
			while (active()) {
				boolean cameraChanged = captureSession();
				if (active() && !cameraChanged) {
					sleep(2000); // camera failed or disconnected: retry
				}
			}
		} catch (Throwable t) {
			Mugshot.LOGGER.error("[Mugshot] camera thread crashed", t);
			setStatus("Mugshot: camera error - " + t.getMessage());
		} finally {
			synchronized (this) {
				if (active()) {
					thread = null;
					latest = null;
				}
			}
		}
	}

	/**
	 * One camera open -> read loop -> release cycle. Returns when stopped or when the camera fails,
	 * or returns true when another camera was picked in the settings and should be opened right away.
	 */
	private boolean captureSession() {
		int cameraIndex = config.cameraIndex;
		String backend = config.cameraBackend;
		// Developer testing without a webcam: -Dmugshot.debugImage=<image file> is used as every camera frame.
		String debugPath = System.getProperty("mugshot.debugImage");
		Mat debugImage = debugPath != null ? Imgcodecs.imread(debugPath) : null;
		if (debugImage != null && debugImage.empty()) {
			setStatus("Mugshot: can't read debug image " + debugPath);
			return false;
		}
		VideoCapture cap = debugImage != null ? null : openCamera(cameraIndex, backend);
		if (cap == null && debugImage == null) {
			setStatus("Mugshot: can't open camera " + (cameraIndex + 1) + " (unplugged, or used by another app such as Discord?)");
			return config.cameraIndex != cameraIndex;
		}

		FaceDetectorYN detector = null;
		Mat frame = new Mat();
		Mat small = new Mat();
		Mat upright = new Mat();
		Mat faces = new Mat();
		Mat crop = new Mat();
		MatOfByte jpegBuf = new MatOfByte();
		try {
			setStatus(config.faceCrop ? LOOKING : "Mugshot: camera on");
			Size detectorSize = null;
			int failedReads = 0;
			int blackFrames = 0;
			long lastFaceTime = 0;
			long lastPublish = 0;
			// Smoothed face square in full-frame pixels.
			double cx = 0, cy = 0, side = 0, tilt = 0;
			boolean haveFace = false;

			while (active()) {
				if (config.cameraIndex != cameraIndex) {
					return true;
				}
				boolean gotFrame;
				if (debugImage != null) {
					debugImage.copyTo(frame);
					sleep(33);
					gotFrame = true;
				} else {
					gotFrame = cap.read(frame);
				}
				if (!gotFrame || frame.empty()) {
					if (++failedReads > 30) {
						setStatus("Mugshot: camera stopped sending images, reconnecting...");
						return false;
					}
					sleep(30);
					continue;
				}
				failedReads = 0;

				// A camera that is covered or busy in another app often delivers pure black frames.
				Scalar mean = Core.mean(frame);
				if (mean.val[0] < 2 && mean.val[1] < 2 && mean.val[2] < 2) {
					if (++blackFrames == 60) {
						setStatus("Mugshot: camera image is black (lens covered, or camera used by another app such as Discord?)");
						latest = null;
						preview = null;
						haveFace = false;
					}
					continue;
				}
				blackFrames = 0;

				int fw = frame.cols();
				int fh = frame.rows();
				if (!config.faceCrop) {
					// Fixed area: nothing to detect, always live.
					haveFace = false;
					setStatus("Mugshot: you're live (fixed crop)!");
					Crop fixed = fixedCrop(fw, fh);
					publishPreview(frame, fixed);
					long time = System.currentTimeMillis();
					if (time - lastPublish >= 1000L / Math.max(1, config.fps)) {
						lastPublish = time;
						publishFace(frame, fixed, crop, jpegBuf);
					}
					continue;
				}
				double scale = Math.min(1.0, (double) DETECT_WIDTH / fw);
				Size dsize = new Size(Math.round(fw * scale), Math.round(fh * scale));
				Imgproc.resize(frame, small, dsize, 0, 0, Imgproc.INTER_AREA);

				if (detector == null) {
					detector = FaceDetectorYN.create(modelFile.toString(), "", dsize, 0.75f, 0.3f, 5000);
					detectorSize = dsize;
				} else if (detectorSize == null || detectorSize.width != dsize.width || detectorSize.height != dsize.height) {
					detector.setInputSize(dsize);
					detectorSize = dsize;
				}

				// The detector reads tilted faces as almost upright. So when following the tilt, it gets the picture turned
				// back by the tilt found so far, and what it still measures is added to that until nothing is left.
				double turned = config.followTilt && haveFace ? tilt : 0;
				float[] best = null;
				if (turned != 0) {
					turn(small, upright, cx * scale, cy * scale, turned);
					detector.detect(upright, faces);
					best = biggestFace(faces);
				}
				if (best == null) {
					turned = 0;
					detector.detect(small, faces);
					best = biggestFace(faces);
				}
				if (best == null && debugImage != null) {
					// Debug image without a real face (e.g. a test pattern): treat the centered square as the face.
					float s = (float) (Math.min(dsize.width, dsize.height) / config.zoom);
					best = new float[]{(float) (dsize.width - s) / 2, (float) (dsize.height - s) / 2, s, s};
				}
				long now = System.currentTimeMillis();

				if (best != null) {
					// YuNet row: x, y, w, h, 5 landmarks (x,y), score. Convert to full-frame coordinates.
					double fx = best[0] / scale, fy = best[1] / scale, fwid = best[2] / scale, fhei = best[3] / scale;
					double size = Math.max(fwid, fhei);
					double newTilt = config.followTilt ? turned + faceTilt(best) : 0;
					double ncx = fx + fwid / 2.0;
					// The detector box is centered on the eyes/nose; move up a bit so forehead and hair fit.
					double ncy = fy + fhei / 2.0 - fhei * 0.08;
					if (turned != 0) {
						// Back from the turned picture to the camera picture.
						double dx = ncx - cx, dy = ncy - cy;
						ncx = cx + dx * Math.cos(turned) - dy * Math.sin(turned);
						ncy = cy + dx * Math.sin(turned) + dy * Math.cos(turned);
					}
					if (!haveFace || Math.abs(ncx - cx) > side * 0.6 || Math.abs(ncy - cy) > side * 0.6) {
						cx = ncx;
						cy = ncy;
						side = size;
						tilt = newTilt;
					} else {
						double a = 0.35; // smoothing, removes jitter
						cx += (ncx - cx) * a;
						cy += (ncy - cy) * a;
						side += (size - side) * a;
						tilt += Math.IEEEremainder(newTilt - tilt, 2 * Math.PI) * 0.6;
					}
					if (!haveFace) {
						setStatus("Mugshot: face found, you're live!");
					}
					haveFace = true;
					lastFaceTime = now;
				} else if (haveFace && now - lastFaceTime > FACE_LOST_GRACE_MS) {
					haveFace = false;
					latest = null;
					setStatus(FACE_LOST);
				}

				if (!haveFace) {
					latest = null; // also clears a leftover fixed-crop image after switching modes
					if (!status.equals(FACE_LOST)) {
						setStatus(LOOKING);
					}
					publishPreview(frame, null);
					continue;
				}
				Crop r = faceCrop(cx, cy, side, config.followTilt ? tilt : 0, fw, fh);
				publishPreview(frame, r);

				long interval = 1000L / Math.max(1, config.fps);
				if (now - lastPublish < interval) {
					continue;
				}
				lastPublish = now;

				publishFace(frame, r, crop, jpegBuf);
			}
			return false;
		} finally {
			synchronized (this) {
				// Don't leave the last picture of this camera around (unless a newer worker already took over).
				if (active()) {
					latest = null;
					preview = null;
				}
			}
			if (cap != null) {
				cap.release();
			}
			if (debugImage != null) {
				debugImage.release();
			}
			frame.release();
			small.release();
			upright.release();
			faces.release();
			crop.release();
			jpegBuf.release();
		}
	}

	/** Crops, scales and encodes the face image that goes on the head. */
	private void publishFace(Mat frame, Crop r, Mat crop, MatOfByte jpegBuf) {
		cropFace(frame, r, crop);
		if (Imgcodecs.imencode(".jpg", crop, jpegBuf, new MatOfInt(Imgcodecs.IMWRITE_JPEG_QUALITY, config.jpegQuality))) {
			byte[] bytes = jpegBuf.toArray();
			if (bytes.length <= Mugshot.MAX_JPEG_BYTES && active()) {
				latest = new Frame(bytes, ++seq);
			}
		}
	}

	/** Turns a picture around a point so that something tilted by {@code angle} becomes upright. The size stays the same. */
	private static void turn(Mat in, Mat out, double centerX, double centerY, double angle) {
		// OpenCV's angles are in degrees and counterclockwise, which is the direction needed to undo a clockwise tilt.
		Mat matrix = Imgproc.getRotationMatrix2D(new Point(centerX, centerY), Math.toDegrees(angle), 1);
		Imgproc.warpAffine(in, out, matrix, in.size(), Imgproc.INTER_LINEAR, Core.BORDER_REPLICATE, new Scalar(0));
		matrix.release();
	}

	/** Cuts the (possibly turned) square out of the frame and scales it to the face image size. */
	private void cropFace(Mat frame, Crop c, Mat out) {
		int s = Math.max(8, (int) Math.round(c.side()));
		double cos = Math.cos(c.angle()), sin = Math.sin(c.angle());
		double half = (s - 1) / 2.0;
		Mat toFrame = new Mat(2, 3, CvType.CV_64F);
		Mat square = new Mat();
		try {
			toFrame.put(0, 0,
				cos, -sin, c.centerX() - 0.5 - half * (cos - sin),
				sin, cos, c.centerY() - 0.5 - half * (sin + cos));
			// Corners of a turned square can stick out of the picture: continue the picture there instead of showing black.
			Imgproc.warpAffine(frame, square, toFrame, new Size(s, s), Imgproc.INTER_LINEAR | Imgproc.WARP_INVERSE_MAP, Core.BORDER_REFLECT_101, new Scalar(0));
			Imgproc.resize(square, out, new Size(Mugshot.FACE_SIZE, Mugshot.FACE_SIZE), 0, 0, Imgproc.INTER_AREA);
			if (config.mirror) {
				Core.flip(out, out, 1);
			}
		} finally {
			toFrame.release();
			square.release();
		}
	}

	private void publishPreview(Mat frame, @Nullable Crop r) {
		if (!previewWanted) {
			return;
		}
		int fw = frame.cols();
		int fh = frame.rows();
		int w = PREVIEW_WIDTH;
		int h = Math.max(1, Math.round((float) w * fh / fw));
		Mat scaled = new Mat();
		try {
			Imgproc.resize(frame, scaled, new Size(w, h), 0, 0, Imgproc.INTER_AREA);
			Imgproc.cvtColor(scaled, scaled, Imgproc.COLOR_BGR2RGBA);
			byte[] rgba = new byte[w * h * 4];
			scaled.get(0, 0, rgba);
			byte[] face = null;
			if (r != null) {
				cropFace(frame, r, scaled);
				Imgproc.cvtColor(scaled, scaled, Imgproc.COLOR_BGR2RGBA);
				face = new byte[Mugshot.FACE_SIZE * Mugshot.FACE_SIZE * 4];
				scaled.get(0, 0, face);
			}
			Preview p = new Preview(rgba, w, h, face, r == null ? null : r.scaled((double) w / fw));
			if (active()) {
				preview = p;
			}
		} finally {
			scaled.release();
		}
	}

	/** Pan is "as seen on screen", so it goes the other way in the unmirrored camera picture when mirroring. */
	private double framePanX() {
		return config.mirror ? -config.panX : config.panX;
	}

	/** Angle of the crop: turning the crop one way turns the picture on the head the other way. */
	private double cropAngle(double tilt) {
		double rotation = Math.toRadians(config.rotation);
		return tilt + (config.mirror ? rotation : -rotation);
	}

	/**
	 * How far the detected face is tilted sideways, in radians, positive = clockwise in the picture. Uses the line between the
	 * eyes and the line from eyes to mouth; whichever is longer counts more, so it also works when looking sideways.
	 */
	private static double faceTilt(float[] face) {
		if (face.length < 14) {
			return 0; // debug image without a real face
		}
		// Landmarks (x, y): eye on the left of the picture, other eye, nose, mouth corner on the left, other mouth corner.
		double eyesX = face[6] - face[4], eyesY = face[7] - face[5];
		double downX = (face[10] + face[12] - face[4] - face[6]) / 2, downY = (face[11] + face[13] - face[5] - face[7]) / 2;
		return Math.atan2(eyesY - downX, eyesX + downY);
	}

	/** Crop around the detected face; full pan moves it by half its size, along the tilted face. */
	private Crop faceCrop(double cx, double cy, double side, double tilt, int fw, int fh) {
		double s = Math.min(side * config.zoom, Math.min(fw, fh));
		double panX = framePanX() * s / 2, panY = config.panY * s / 2;
		double cos = Math.cos(tilt), sin = Math.sin(tilt);
		return squareCrop(cx + panX * cos - panY * sin, cy + panX * sin + panY * cos, s, tilt, fw, fh);
	}

	/** Crop at a fixed place; default zoom shows the full picture height, full pan reaches the edges. */
	private Crop fixedCrop(int fw, int fh) {
		double s = Math.min(fw, fh) * Math.min(1.0, config.zoom / MugshotConfig.DEFAULT_ZOOM);
		double cx = fw / 2.0 + framePanX() * (fw - s) / 2;
		double cy = fh / 2.0 + config.panY * (fh - s) / 2;
		return squareCrop(cx, cy, s, 0, fw, fh);
	}

	private @Nullable VideoCapture openCamera(int cameraIndex, String backend) {
		for (int api : backends(backend)) {
			VideoCapture cap = new VideoCapture(cameraIndex, api);
			if (cap.isOpened()) {
				cap.set(Videoio.CAP_PROP_FRAME_WIDTH, 640);
				cap.set(Videoio.CAP_PROP_FRAME_HEIGHT, 480);
				Mugshot.LOGGER.info("[Mugshot] opened camera {} with backend {}", cameraIndex, cap.getBackendName());
				return cap;
			}
			cap.release();
		}
		return null;
	}

	private static List<Integer> backends(String backend) {
		boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
		if (!windows) {
			return List.of(Videoio.CAP_ANY);
		}
		return switch (backend) {
			case "dshow" -> List.of(Videoio.CAP_DSHOW);
			case "msmf" -> List.of(Videoio.CAP_MSMF);
			default -> List.of(Videoio.CAP_DSHOW, Videoio.CAP_MSMF);
		};
	}

	/** Largest detected face (by area), or null. */
	private static float @Nullable [] biggestFace(Mat faces) {
		if (faces.empty() || faces.cols() < 15) {
			return null;
		}
		float[] best = null;
		float bestArea = 0;
		float[] row = new float[faces.cols()];
		for (int i = 0; i < faces.rows(); i++) {
			faces.get(i, 0, row);
			float area = row[2] * row[3];
			if (area > bestArea) {
				bestArea = area;
				best = row.clone();
			}
		}
		return best;
	}

	/** A square of the requested side centered on (cx, cy), shifted/shrunk to stay inside the frame (before turning it). */
	private Crop squareCrop(double cx, double cy, double wanted, double tilt, int fw, int fh) {
		double s = Math.max(8, Math.min(wanted, Math.min(fw, fh)));
		double x = Math.max(s / 2, Math.min(cx, fw - s / 2));
		double y = Math.max(s / 2, Math.min(cy, fh - s / 2));
		return new Crop(x, y, s, cropAngle(tilt), tilt);
	}

	private static synchronized boolean ensureOpenCv() {
		if (openCvLoaded) {
			return true;
		}
		if (openCvError != null) {
			return false;
		}
		try {
			nu.pattern.OpenCV.loadLocally();
			Path model = Files.createTempFile("mugshot-yunet", ".onnx");
			model.toFile().deleteOnExit();
			try (InputStream in = FaceCapture.class.getResourceAsStream(MODEL_RESOURCE)) {
				if (in == null) {
					throw new IOException("missing " + MODEL_RESOURCE + " in mod jar");
				}
				Files.copy(in, model, StandardCopyOption.REPLACE_EXISTING);
			}
			modelFile = model;
			openCvLoaded = true;
			Mugshot.LOGGER.info("[Mugshot] OpenCV {} loaded", Core.VERSION);
			return true;
		} catch (Throwable t) {
			openCvError = t;
			Mugshot.LOGGER.error("[Mugshot] could not load OpenCV", t);
			return false;
		}
	}

	private static void sleep(long ms) {
		try {
			Thread.sleep(ms);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}
}
