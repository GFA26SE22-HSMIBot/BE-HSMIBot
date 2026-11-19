package com.hsmibot.face.live;

/** One READY embedding in the live-recognition gallery. Vectors are never exposed on user APIs. */
public record LiveGalleryEntry(String subjectKind, Long subjectId, String displayName, float[] vector,
        java.time.Instant validUntil) {
    public LiveGalleryEntry(String subjectKind, Long subjectId, String displayName, float[] vector) {
        this(subjectKind, subjectId, displayName, vector, null);
    }
}
