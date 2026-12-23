package com.ondemandmonitoring.user.avatar;

import com.ondemandmonitoring.media.cleanup.ObjectCleanupGuard;
import com.ondemandmonitoring.media.service.IMediaObjectStorage;
import com.ondemandmonitoring.media.service.StorageLayout;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class AvatarCleanupGuard implements ObjectCleanupGuard {
    static final String TYPE = "USER_AVATAR";
    private final JdbcTemplate db;
    private final IMediaObjectStorage storage;

    public String type() { return TYPE; }

    boolean owned(String key, String id) {
        if (id == null || !id.matches("[a-zA-Z0-9_-]+") || key == null) return false;
        String prefix = StorageLayout.of(storage).avatars() + id + "/";
        return key.startsWith(prefix) && key.substring(prefix.length()).matches("[0-9a-f-]{36}[.]jpg");
    }

    public Decision inspect(String bucket, String key, String id) {
        if (!storage.bucket().equals(bucket) || !owned(key, id))
            throw new IllegalArgumentException("Outside avatar scope");
        var lock = db.queryForList("SELECT id FROM users WHERE id=? FOR UPDATE SKIP LOCKED", id);
        if (lock.isEmpty() && Boolean.TRUE.equals(db.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM users WHERE id=?)", Boolean.class, id))) return Decision.DEFER;
        return Boolean.TRUE.equals(db.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM users WHERE avatar_s3_key=?)", Boolean.class, key))
                ? Decision.REFERENCED : Decision.DELETE;
    }
}
