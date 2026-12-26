package com.ondemandmonitoring.user.avatar;

import com.ondemandmonitoring.common.exception.ApiException;
import com.ondemandmonitoring.common.exception.ErrorCode;
import org.springframework.web.multipart.MultipartFile;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.*;
import java.util.Locale;
import java.util.Set;

final class AvatarImage {
    private static final int SIZE = 512;
    private static final int MAX_BYTES = 5 * 1024 * 1024;
    private AvatarImage() {}

    static byte[] normalize(MultipartFile file) {
        if (file.isEmpty() || file.getSize() > MAX_BYTES) throw invalid();
        try (var stream = file.getInputStream(); var input = new MemoryCacheImageInputStream(stream)) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) throw invalid();
            var reader = readers.next();
            try {
                String format = reader.getFormatName().toLowerCase(Locale.ROOT);
                if (!Set.of("jpeg", "png", "webp").contains(format)
                        || !("image/" + format).equalsIgnoreCase(file.getContentType())) throw invalid();
                reader.setInput(input, true, true);
                int w = reader.getWidth(0), h = reader.getHeight(0);
                int side = Math.min(w, h);
                if (side < 128 || (long) w * h > 16_000_000 || Math.max(w,h) > 8192) throw invalid();
                var source = reader.read(0);
                var target = new BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_RGB);
                var g = target.createGraphics();
                try {
                    g.setColor(Color.WHITE);
                    g.fillRect(0, 0, SIZE, SIZE);
                    g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                    int x = (w-side)/2, y = (h-side)/2;
                    g.drawImage(source, 0, 0, SIZE, SIZE, x, y, x+side, y+side, null);
                } finally {
                    g.dispose();
                }
                var output = new ByteArrayOutputStream();
                if (!ImageIO.write(target, "jpeg", output)) throw invalid();
                return output.toByteArray();
            } finally {
                reader.dispose();
            }
        } catch (IOException | RuntimeException e) {
            throw invalid();
        }
    }

    private static ApiException invalid() {
        return new ApiException(ErrorCode.INVALID_REQUEST, "Invalid avatar. Use JPEG, PNG or WebP, 128px minimum, up to 5 MB and 16 MP.");
    }
}
