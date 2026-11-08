package com.hsmibot.media.service;

import java.util.Objects;
import java.util.UUID;

/** Internal request identity; all fields must still be checked against the locked ledger row. */
public record UploadAttemptContext(long mediaId, UUID operationId, long generation, UUID attemptToken,
                                   UUID stagingToken, String objectKey) {
    public UploadAttemptContext {
        if(mediaId<=0 || generation<=0)throw new IllegalArgumentException("Invalid upload attempt");
        Objects.requireNonNull(operationId);Objects.requireNonNull(attemptToken);Objects.requireNonNull(stagingToken);Objects.requireNonNull(objectKey);
    }
    public static UploadAttemptContext from(MediaUploadAdmission.Attempt attempt){
        Objects.requireNonNull(attempt);
        return new UploadAttemptContext(attempt.mediaId(),attempt.operationId(),attempt.generation(),attempt.attemptToken(),attempt.stagingToken(),attempt.objectKey());
    }
}
