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
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import org.springframework.stereotype.Component;

/**
 * Decodes a JPEG, PNG or other ImageIO-readable product photo, rejects absurd dimensions, scales the long edge down,
 * and writes a new JPEG. The writer is given no metadata, so EXIF, GPS and camera fields from the upload are dropped.
 */
@Component
public class ImageIoSanitizer implements ImageSanitizer {

	static final int MAX_SOURCE_EDGE = 8_000;
	static final long MAX_PIXELS = 24_000_000L;
	static final int MAX_STORED_EDGE = 1_600;

	private final ObjectStorage storage;

	public ImageIoSanitizer(ObjectStorage storage) {
		this.storage = storage;
	}

	@Override
	public Result sanitize(String objectKey, long maxBytes) {
		if (objectKey == null || objectKey.isBlank() || objectKey.contains("..") || objectKey.startsWith("/") || objectKey.contains("\\")) {
			return Result.reject("upload_path_invalid");
		}
		byte[] original;
		try {
			original = storage.read(objectKey).orElse(null);
		} catch (RuntimeException e) {
			return Result.reject("storage_unavailable");
		}
		if (original == null || original.length < 1) {
			return Result.reject("upload_missing");
		}
		if (original.length > maxBytes) {
			return Result.reject("upload_too_large");
		}
		BufferedImage decoded;
		try {
			decoded = ImageIO.read(new ByteArrayInputStream(original));
		} catch (Exception e) {
			return Result.reject("upload_malformed");
		}
		if (decoded == null) {
			return Result.reject("upload_malformed");
		}
		int width = decoded.getWidth();
		int height = decoded.getHeight();
		if (width < 1 || height < 1 || width > MAX_SOURCE_EDGE || height > MAX_SOURCE_EDGE || (long) width * height > MAX_PIXELS) {
			return Result.reject("upload_dimensions");
		}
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
		byte[] jpeg = writeJpeg(rgb);
		if (jpeg == null || jpeg.length < 1 || jpeg.length > maxBytes) {
			return Result.reject(jpeg != null && jpeg.length > maxBytes ? "upload_too_large" : "upload_malformed");
		}
		try {
			storage.put(objectKey, jpeg, "image/jpeg");
		} catch (RuntimeException e) {
			return Result.reject("storage_unavailable");
		}
		return Result.ok(jpeg.length, "image/jpeg");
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
