package com.ondemandmonitoring.user.avatar;

import com.ondemandmonitoring.user.service.AuthenticatedUserResolver;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping({"/api/users/me/avatar", "/api/v1/users/me/avatar"})
@RequiredArgsConstructor
public class AvatarController {
    private final AuthenticatedUserResolver current;
    private final AvatarStorageService avatars;

    @PutMapping(consumes = "multipart/form-data")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void upload(@RequestPart("file") MultipartFile file) {
        avatars.replace(current.getCurrentUserId(), file);
    }

    @DeleteMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete() {
        avatars.remove(current.getCurrentUserId());
    }
}
