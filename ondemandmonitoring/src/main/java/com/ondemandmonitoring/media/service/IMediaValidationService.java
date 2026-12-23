package com.ondemandmonitoring.media.service;

public interface IMediaValidationService {

    enum Outcome { HANDLED, IGNORED, UNMATCHED_UPLOAD }

    Outcome processObjectCreated(String bucket, String key, String eventIdentity);
}
