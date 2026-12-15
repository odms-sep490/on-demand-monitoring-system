package com.ondemandmonitoring.media.service;

import com.ondemandmonitoring.media.domain.MediaAsset;

public interface IMediaPreviewService {
    String thumbnailUrl(MediaAsset asset);
    String previewUrl(MediaAsset asset);
}
