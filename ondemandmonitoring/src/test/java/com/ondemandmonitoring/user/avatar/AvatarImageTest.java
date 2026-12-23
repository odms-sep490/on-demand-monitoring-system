package com.ondemandmonitoring.user.avatar;

import com.ondemandmonitoring.common.exception.ApiException;
import com.ondemandmonitoring.media.service.IMediaObjectStorage;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AvatarImageTest {
    MockMultipartFile image(int size, String mime) throws Exception {
        var out = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(size, 160, BufferedImage.TYPE_INT_ARGB), "png", out);
        return new MockMultipartFile("file","sample.png",mime,out.toByteArray());
    }

    @Test void cropsAndEncodesCleanJpeg() throws Exception {
        byte[] bytes = AvatarImage.normalize(image(500,"image/png"));
        assertEquals(0xff, bytes[0]&255);
        assertEquals(0xd8, bytes[1]&255);
        var decoded = ImageIO.read(new ByteArrayInputStream(bytes));
        assertEquals(512, decoded.getWidth());
        assertEquals(512, decoded.getHeight());
    }

    @Test void rejectsInvalidFiles() {
        assertThrows(ApiException.class, () -> AvatarImage.normalize(image(100, "image/png")));
        assertThrows(ApiException.class, () -> AvatarImage.normalize(image(200, "image/jpeg")));
        assertThrows(ApiException.class, () -> AvatarImage.normalize(new MockMultipartFile("file", "x.png","image/png","<svg/>".getBytes())));
        assertThrows(ApiException.class, () -> AvatarImage.normalize(new MockMultipartFile("file",new byte[5242881])));
    }

    @Test void guardRejectsCrossScopeKeysBeforeReadingDatabase() {
        var storage = mock(IMediaObjectStorage.class);
        when(storage.bucket()).thenReturn("dev");
        var db = mock(JdbcTemplate.class);
        var guard = new AvatarCleanupGuard(db,storage);
        String key = "users/avatars/a/"+ UUID.randomUUID()+".jpg";
        assertThrows(IllegalArgumentException.class, () -> guard.inspect("prod",key,"a"));
        assertThrows(IllegalArgumentException.class, () -> guard.inspect("dev",key,"b"));
        assertThrows(IllegalArgumentException.class, () -> guard.inspect("dev","drone-media/a/x.jpg","a"));
        verifyNoInteractions(db);
    }
}
