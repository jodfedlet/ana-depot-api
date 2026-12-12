package com.anadepot.infra.catalog;

import com.anadepot.core.catalog.repository.ObjectStorage;
import com.anadepot.core.catalog.service.ImageSanitizer;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Iterator;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import org.springframework.stereotype.Component;

/**
 * Decodes a JPEG, PNG or WebP product photo (WebP through the TwelveMonkeys reader), rejects absurd dimensions, scales the long edge down, and writes a new JPEG. The writer is given no metadata, so EXIF, GPS and camera fields
 * from the upload are dropped.
 *
 * SEC-002 (decompression bombs): a small file can declare a huge raster (a 1 MB PNG of 20 000 x 20 000 pixels needs 1.6 GB decoded; with {@code -XX:+ExitOnOutOfMemoryError}
 * the JVM exits). So the dimensions are read from the image HEADER first and checked before any pixel is decoded; a large but allowed image is decoded subsampled, so the raster
 * never exceeds about {@link #MAX_STORED_EDGE} on its long edge times the subsampling remainder; and at most {@link #MAX_CONCURRENT_DECODES} images are decoded at once (a busy
 * decoder answers {@code image_processing_busy}, a retryable condition, instead of queueing unbounded memory).
 */
@Component
public class ImageIoSanitizer implements ImageSanitizer {

	static final int MAX_SOURCE_EDGE = 8_000;
	static final long MAX_PIXELS = 24_000_000L;
	static final int MAX_STORED_EDGE = 1_600;
	static final int MAX_CONCURRENT_DECODES = 2;
	static final String BUSY = "image_processing_busy";
	/** Formats the upload step accepts AND a registered reader can decode. Anything else (GIF, BMP, TIFF, ... even when renamed) is malformed. */
	private static final Set<String> FORMATS = Set.of("jpeg", "png", "webp");
	private static final Semaphore DECODES = new Semaphore(MAX_CONCURRENT_DECODES, true);

	private final ObjectStorage storage;

	public ImageIoSanitizer(ObjectStorage storage) {
		this.storage = storage;
		// The WebP reader is a service-registry plugin. In the packaged (nested-jar) application ImageIO only sees plugins of the class loader that scans, so
		// scan here, on the application's class loader, instead of relying on whichever thread touches ImageIO first. Idempotent.
		ImageIO.scanForPlugins();
	}

	@Override
	public Result sanitize(String sourceKey, String targetKey, long maxBytes) {
		if (!safeKey(sourceKey) || !safeKey(targetKey)) {
			return Result.reject("upload_path_invalid");
		}
		byte[] original;
		try {
			original = storage.read(sourceKey).orElse(null);
		} catch (RuntimeException e) {
			return Result.reject("storage_unavailable");
		}
		if (original == null || original.length < 1) {
			return Result.reject("upload_missing");
		}
		if (original.length > maxBytes) {
			return Result.reject("upload_too_large");
		}
		boolean acquired;
		try {
			acquired = DECODES.tryAcquire(10, TimeUnit.SECONDS);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return Result.reject(BUSY);
		}
		if (!acquired) {
			return Result.reject(BUSY);
		}
		byte[] jpeg;
		try {
			var decoded = decodeBounded(original);
			if (decoded.problem() != null) {
				return Result.reject(decoded.problem());
			}
			jpeg = writeJpeg(scaled(decoded.image()));
		} finally {
			DECODES.release();
		}
		if (jpeg == null || jpeg.length < 1 || jpeg.length > maxBytes) {
			return Result.reject(jpeg != null && jpeg.length > maxBytes ? "upload_too_large" : "upload_malformed");
		}
		try {
			storage.put(targetKey, jpeg, "image/jpeg");
		} catch (RuntimeException e) {
			return Result.reject("storage_unavailable");
		}
		return Result.ok(jpeg.length, "image/jpeg");
	}

	private static boolean safeKey(String key) {
		return key != null && !key.isBlank() && !key.contains("..") && !key.startsWith("/") && !key.contains("\\");
	}

	record Decoded(BufferedImage image, String problem) {
	}

	/** Header first: the dimensions are checked before a single pixel is allocated; then a (subsampled) decode of the first image only. */
	static Decoded decodeBounded(byte[] bytes) {
		try (var in = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
			if (in == null) {
				return new Decoded(null, "upload_malformed");
			}
			Iterator<ImageReader> readers = ImageIO.getImageReaders(in);
			if (!readers.hasNext()) {
				return new Decoded(null, "upload_malformed");
			}
			ImageReader reader = readers.next();
			try {
				if (!FORMATS.contains(reader.getFormatName().toLowerCase(java.util.Locale.ROOT))) {
					return new Decoded(null, "upload_malformed");
				}
				reader.setInput(in, true, true);   // first image only, metadata ignored
				int width = reader.getWidth(0);
				int height = reader.getHeight(0);
				if (width < 1 || height < 1 || width > MAX_SOURCE_EDGE || height > MAX_SOURCE_EDGE || (long) width * height > MAX_PIXELS) {
					return new Decoded(null, "upload_dimensions");
				}
				var param = reader.getDefaultReadParam();
				int step = Math.max(1, Math.max(width, height) / MAX_STORED_EDGE);
				if (step > 1) {
					param.setSourceSubsampling(step, step, 0, 0);
				}
				var image = reader.read(0, param);
				return image == null ? new Decoded(null, "upload_malformed") : new Decoded(image, null);
			} finally {
				reader.dispose();
			}
		} catch (Exception e) {
			return new Decoded(null, "upload_malformed");
		}
	}

	/** RGB on white (transparency flattened), long edge at most {@link #MAX_STORED_EDGE}. */
	private static BufferedImage scaled(BufferedImage decoded) {
		int width = decoded.getWidth();
		int height = decoded.getHeight();
		int longEdge = Math.max(width, height);
		double scale = longEdge <= MAX_STORED_EDGE ? 1d : MAX_STORED_EDGE / (double) longEdge;
		int targetW = Math.max(1, (int) Math.round(width * scale));
		int targetH = Math.max(1, (int) Math.round(height * scale));
		var rgb = new BufferedImage(targetW, targetH, BufferedImage.TYPE_INT_RGB);
		Graphics2D graphics = rgb.createGraphics();
		try {
			graphics.setColor(Color.WHITE);
			graphics.fillRect(0, 0, targetW, targetH);
			graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
			graphics.drawImage(decoded, 0, 0, targetW, targetH, null);
		} finally {
			graphics.dispose();
		}
		return rgb;
	}

	/** JPEG with an explicit quality and a null metadata tree: no EXIF, GPS, Make or Model survives. */
	static byte[] writeJpeg(BufferedImage image) {
		Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("jpeg");
		if (!writers.hasNext()) {
			return null;
		}
		ImageWriter writer = writers.next();
		try {
			var out = new ByteArrayOutputStream();
			writer.setOutput(new MemoryCacheImageOutputStream(out));
			ImageWriteParam param = writer.getDefaultWriteParam();
			if (param.canWriteCompressed()) {
				param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
				param.setCompressionQuality(0.82f);
			}
			writer.write(null, new IIOImage(image, null, null), param);
			return out.toByteArray();
		} catch (Exception e) {
			return null;
		} finally {
			writer.dispose();
		}
	}
}
