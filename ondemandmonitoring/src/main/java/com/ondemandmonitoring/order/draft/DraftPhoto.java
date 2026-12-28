package com.ondemandmonitoring.order.draft;

import com.ondemandmonitoring.common.exception.*;
import java.io.*;
import java.security.*;
import java.util.HexFormat;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import org.springframework.web.multipart.MultipartFile;

// The browser normalizes JPEG, PNG and WebP to oriented JPEG. Never trust MIME or EXIF.
record DraftPhoto(byte[] bytes, int width, int height, String hash) {
  static String digest(byte[] data) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  static DraftPhoto read(MultipartFile part, int maxMb) {
    if (part.isEmpty() || part.getSize() > maxMb * DraftReferenceRepository.MB)
      throw new ApiException(ErrorCode.INVALID_REQUEST, "Dung lượng ảnh không hợp lệ.");
    try (var input = new MemoryCacheImageInputStream(part.getInputStream())) {
      var reader = ImageIO.getImageReadersByFormatName("JPEG").next();
      try {
        reader.setInput(input, true, true);
        int w = reader.getWidth(0), h = reader.getHeight(0);
        if (w > 2560 || h > 2560) throw new IOException();
        var image = reader.read(0);
        var output = new ByteArrayOutputStream();
        var writer = ImageIO.getImageWritersByFormatName("JPEG").next();
        try (var stream = new javax.imageio.stream.MemoryCacheImageOutputStream(output)) {
          writer.setOutput(stream);
          var params = writer.getDefaultWriteParam();
          params.setCompressionMode(javax.imageio.ImageWriteParam.MODE_EXPLICIT);
          params.setCompressionQuality(.9f);
          writer.write(null, new javax.imageio.IIOImage(image, null, null), params);
        } finally {
          writer.dispose();
        }
        byte[] bytes = output.toByteArray();
        return new DraftPhoto(
            bytes,
            w,
            h,
            digest(bytes));
      } finally {
        reader.dispose();
      }
    } catch (IOException | RuntimeException ex) {
      throw new ApiException(ErrorCode.INVALID_REQUEST, "Ảnh không hợp lệ hoặc vượt 2560 px.");
    }
  }
}
