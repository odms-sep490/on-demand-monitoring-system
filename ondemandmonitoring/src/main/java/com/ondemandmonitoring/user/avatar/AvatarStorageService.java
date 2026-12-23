package com.ondemandmonitoring.user.avatar;

import com.ondemandmonitoring.common.exception.ApiException;
import com.ondemandmonitoring.common.exception.ErrorCode;
import com.ondemandmonitoring.media.cleanup.ObjectCleanupOutbox;
import com.ondemandmonitoring.media.service.IMediaObjectStorage;
import com.ondemandmonitoring.media.service.StorageLayout;
import java.io.ByteArrayInputStream;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

@Service
@RequiredArgsConstructor
@Slf4j
public class AvatarStorageService {
    private final JdbcTemplate db;
    private final PlatformTransactionManager transactions;
    private final IMediaObjectStorage storage;
    private final AvatarCleanupGuard guard;
    private final ObjectCleanupOutbox outbox;

    public String url(String userId, String key) {
        if (!guard.owned(key, userId)) return null;
        return storage.createPresignedGetUrl(storage.bucket(), key);
    }

    public void replace(String id, MultipartFile file) {
        byte[] jpeg = AvatarImage.normalize(file);
        String key = StorageLayout.of(storage).avatars() + id + "/" + UUID.randomUUID() + ".jpg";
        if (!guard.owned(key, id)) throw new ApiException(ErrorCode.INVALID_REQUEST);
        String reservation = outbox.reserveUpload(storage.bucket(), key, AvatarCleanupGuard.TYPE, id);
        change(id, key, reservation, jpeg);
    }

    public void remove(String id) {
        change(id, null, null, null);
    }

    private void change(String id, String key, String reservation, byte[] jpeg) {
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            String old = db.queryForObject("SELECT avatar_s3_key FROM users WHERE id=? FOR UPDATE", String.class, id);
            if (reservation != null) {
                // Hold the reservation lock through PUT so even a slow upload cannot race cleanup.
                outbox.protectReservation(reservation);
                try {
                    storage.put(key, "image/jpeg", jpeg.length, new ByteArrayInputStream(jpeg), "user-avatar");
                } catch (RuntimeException failure) {
                    log.warn("Avatar upload failed userId={} type={}", id, failure.getClass().getSimpleName());
                    throw new ApiException(ErrorCode.MEDIA_STORAGE_UNAVAILABLE);
                }
            } else if (old == null) return;
            db.update("UPDATE users SET avatar_s3_key=?, avatar_updated_at=clock_timestamp() WHERE id=?", key, id);
            if (guard.owned(old, id)) outbox.enqueue(storage.bucket(), old, AvatarCleanupGuard.TYPE, id);
            if (reservation != null) outbox.cancelReservation(reservation);
        });
        log.info("{} userId={}", key == null ? "AVATAR_REMOVED" : "AVATAR_UPDATED", id);
    }
}
