package dev.facecam.client.camera;

import dev.facecam.FaceCam;
import dev.facecam.client.FaceCamConfig;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Locale;
import org.opencv.core.Core;
import org.opencv.core.Mat;
import org.opencv.core.MatOfByte;
import org.opencv.core.MatOfInt;
import org.opencv.core.Rect;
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
 * crops a square around it, scales it to {@link FaceCam#FACE_SIZE} and JPEG-encodes it.
 * The game thread picks up the newest frame with {@link #latestFrame()}.
 */
public final class FaceCapture {
	/** A finished face image. {@code seq} increases with every new frame. */
	public record Frame(byte[] jpeg, long seq) {
	}

	private static final String MODEL_RESOURCE = "/facecam/face_detection_yunet_2023mar.onnx";
	/** Frames are downscaled to this width before detection (speed); the crop uses the full-resolution frame. */
	private static final int DETECT_WIDTH = 320;
	/** How long the last face position is kept when the detector briefly loses the face. */
	private static final long FACE_LOST_GRACE_MS = 1500;

	private static boolean openCvLoaded;
	private static @Nullable Throwable openCvError;
	private static @Nullable Path modelFile;

	private final FaceCamConfig config;
	/** The current worker thread; a worker keeps going only while it is still this thread. */
	private volatile @Nullable Thread thread;

	private volatile @Nullable Frame latest;
	private volatile String status = "";
	private volatile int statusVersion;
	private long seq;

	public FaceCapture(FaceCamConfig config) {
		this.config = config;
	}

	public synchronized void start() {
		if (thread != null) {
			return;
		}
		latest = null;
		Thread t = new Thread(this::run, "FaceCam camera");
		t.setDaemon(true);
		thread = t;
		t.start();
	}

	public void stop() {
		Thread t;
		synchronized (this) {
			t = thread;
			thread = null;
			latest = null;
		}
		// Joined outside the lock: the worker takes the lock in its finally block.
		if (t != null) {
			try {
				// Wait briefly so the camera is released before it might be opened again.
				t.join(2000);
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
			FaceCam.LOGGER.info("[FaceCam] {}", s);
		}
	}

	private void run() {
		try {
			if (!ensureOpenCv()) {
				setStatus("FaceCam: OpenCV failed to load (" + openCvError + ")");
				return;
			}
			while (active()) {
				captureSession();
				if (active()) {
					sleep(2000); // camera failed or disconnected: retry
				}
			}
		} catch (Throwable t) {
			FaceCam.LOGGER.error("[FaceCam] camera thread crashed", t);
			setStatus("FaceCam: camera error - " + t.getMessage());
		} finally {
			synchronized (this) {
				if (active()) {
					thread = null;
					latest = null;
				}
			}
		}
	}

	/** One camera open -> read loop -> release cycle. Returns when stopped or when the camera fails. */
	private void captureSession() {
		// Developer testing without a webcam: -Dfacecam.debugImage=<image file> is used as every camera frame.
		String debugPath = System.getProperty("facecam.debugImage");
		Mat debugImage = debugPath != null ? Imgcodecs.imread(debugPath) : null;
		if (debugImage != null && debugImage.empty()) {
			setStatus("FaceCam: can't read debug image " + debugPath);
			return;
		}
		VideoCapture cap = debugImage != null ? null : openCamera();
		if (cap == null && debugImage == null) {
			setStatus("FaceCam: can't open camera " + config.cameraIndex + " (unplugged, or used by another app such as Discord?)");
			return;
		}

		FaceDetectorYN detector = null;
		Mat frame = new Mat();
		Mat small = new Mat();
		Mat faces = new Mat();
		Mat crop = new Mat();
		MatOfByte jpegBuf = new MatOfByte();
		try {
			setStatus("FaceCam: camera on, looking for your face...");
			Size detectorSize = null;
			int failedReads = 0;
			int blackFrames = 0;
			long lastFaceTime = 0;
			long lastPublish = 0;
			// Smoothed face square in full-frame pixels.
			double cx = 0, cy = 0, side = 0;
			boolean haveFace = false;

			while (active()) {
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
						setStatus("FaceCam: camera stopped sending images, reconnecting...");
						return;
					}
					sleep(30);
					continue;
				}
				failedReads = 0;

				// A camera that is covered or busy in another app often delivers pure black frames.
				Scalar mean = Core.mean(frame);
				if (mean.val[0] < 2 && mean.val[1] < 2 && mean.val[2] < 2) {
					if (++blackFrames == 60) {
						setStatus("FaceCam: camera image is black (lens covered, or camera used by another app such as Discord?)");
						latest = null;
					}
					continue;
				}
				blackFrames = 0;

				int fw = frame.cols();
				int fh = frame.rows();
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

				detector.detect(small, faces);
				float[] best = biggestFace(faces);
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
					double ncx = fx + fwid / 2.0;
					// The detector box is centered on the eyes/nose; move up a bit so forehead and hair fit.
					double ncy = fy + fhei / 2.0 - fhei * 0.08;
					if (!haveFace || Math.abs(ncx - cx) > side * 0.6 || Math.abs(ncy - cy) > side * 0.6) {
						cx = ncx;
						cy = ncy;
						side = size;
					} else {
						double a = 0.35; // smoothing, removes jitter
						cx += (ncx - cx) * a;
						cy += (ncy - cy) * a;
						side += (size - side) * a;
					}
					if (!haveFace) {
						setStatus("FaceCam: face found, you're live!");
					}
					haveFace = true;
					lastFaceTime = now;
				} else if (haveFace && now - lastFaceTime > FACE_LOST_GRACE_MS) {
					haveFace = false;
					latest = null;
					setStatus("FaceCam: can't see your face");
				}

				if (!haveFace) {
					continue;
				}

				long interval = 1000L / Math.max(1, config.fps);
				if (now - lastPublish < interval) {
					continue;
				}
				lastPublish = now;

				Rect r = squareCrop(cx, cy, side * config.zoom, fw, fh);
				Mat roi = frame.submat(r);
				Imgproc.resize(roi, crop, new Size(FaceCam.FACE_SIZE, FaceCam.FACE_SIZE), 0, 0, Imgproc.INTER_AREA);
				roi.release();
				if (config.mirror) {
					Core.flip(crop, crop, 1);
				}
				if (Imgcodecs.imencode(".jpg", crop, jpegBuf, new MatOfInt(Imgcodecs.IMWRITE_JPEG_QUALITY, config.jpegQuality))) {
					byte[] bytes = jpegBuf.toArray();
					if (bytes.length <= FaceCam.MAX_JPEG_BYTES && active()) {
						latest = new Frame(bytes, ++seq);
					}
				}
			}
		} finally {
			if (cap != null) {
				cap.release();
			}
			if (debugImage != null) {
				debugImage.release();
			}
			frame.release();
			small.release();
			faces.release();
			crop.release();
			jpegBuf.release();
		}
	}

	private @Nullable VideoCapture openCamera() {
		for (int api : backends()) {
			VideoCapture cap = new VideoCapture(config.cameraIndex, api);
			if (cap.isOpened()) {
				cap.set(Videoio.CAP_PROP_FRAME_WIDTH, 640);
				cap.set(Videoio.CAP_PROP_FRAME_HEIGHT, 480);
				FaceCam.LOGGER.info("[FaceCam] opened camera {} with backend {}", config.cameraIndex, cap.getBackendName());
				return cap;
			}
			cap.release();
		}
		return null;
	}

	private List<Integer> backends() {
		boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
		if (!windows) {
			return List.of(Videoio.CAP_ANY);
		}
		return switch (config.cameraBackend) {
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

	/** A square of the requested side centered on (cx, cy), shifted/shrunk to stay inside the frame. */
	static Rect squareCrop(double cx, double cy, double wanted, int fw, int fh) {
		int s = (int) Math.round(Math.min(wanted, Math.min(fw, fh)));
		s = Math.max(s, 8);
		int x = (int) Math.round(cx - s / 2.0);
		int y = (int) Math.round(cy - s / 2.0);
		x = Math.max(0, Math.min(x, fw - s));
		y = Math.max(0, Math.min(y, fh - s));
		return new Rect(x, y, s, s);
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
			Path model = Files.createTempFile("facecam-yunet", ".onnx");
			model.toFile().deleteOnExit();
			try (InputStream in = FaceCapture.class.getResourceAsStream(MODEL_RESOURCE)) {
				if (in == null) {
					throw new IOException("missing " + MODEL_RESOURCE + " in mod jar");
				}
				Files.copy(in, model, StandardCopyOption.REPLACE_EXISTING);
			}
			modelFile = model;
			openCvLoaded = true;
			FaceCam.LOGGER.info("[FaceCam] OpenCV {} loaded", Core.VERSION);
			return true;
		} catch (Throwable t) {
			openCvError = t;
			FaceCam.LOGGER.error("[FaceCam] could not load OpenCV", t);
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
