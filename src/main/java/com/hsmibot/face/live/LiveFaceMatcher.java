package com.hsmibot.face.live;

import com.hsmibot.face.recognition.FaceRecognizer;
import java.util.*;

/**
 * Same cosine thresholds as FACE-04 {@link FaceRecognizer}, plus VISITOR when the best match is a visitor.
 * Thresholds stay configurable; they are not calibrated on robot camera images yet.
 */
public final class LiveFaceMatcher {
    private LiveFaceMatcher() {}

    public record Result(String status, String reason, LiveGalleryEntry subject, Double similarity, Double margin) {}

    public static Result match(float[] embedding, List<LiveGalleryEntry> gallery, FaceRecognizer.Thresholds t) {
        if (embedding == null) return new Result("UNVERIFIED", "NO_USABLE_FACE", null, null, null);
        if (gallery == null || gallery.isEmpty()) return new Result("UNVERIFIED", "GALLERY_EMPTY", null, null, null);
        var perSubject = new HashMap<String, double[]>(); // key -> [sim, subjectIndex]
        var indexed = new ArrayList<LiveGalleryEntry>();
        for (var entry : gallery) {
            indexed.add(entry);
            String key = entry.subjectKind() + ":" + entry.subjectId();
            double sim = FaceRecognizer.cosine(embedding, entry.vector());
            var prev = perSubject.get(key);
            if (prev == null || sim > prev[0]) perSubject.put(key, new double[]{sim, indexed.size() - 1});
        }
        var ranked = perSubject.entrySet().stream()
                .sorted((a, b) -> Double.compare(b.getValue()[0], a.getValue()[0])).toList();
        double best = ranked.getFirst().getValue()[0];
        double second = ranked.size() > 1 ? ranked.get(1).getValue()[0] : 0;
        double margin = best - second;
        var winner = indexed.get((int) ranked.getFirst().getValue()[1]);
        if (best >= t.knownMinSimilarity() && margin >= t.knownMinMargin()) {
            String status = "VISITOR".equals(winner.subjectKind()) ? "VISITOR" : "KNOWN";
            return new Result(status, "MATCH", winner, round(best), round(margin));
        }
        if (best <= t.unknownMaxSimilarity()) return new Result("UNKNOWN", "NO_MATCH", null, round(best), round(margin));
        return new Result("UNVERIFIED", "AMBIGUOUS", null, round(best), round(margin));
    }

    private static double round(double v) { return Math.round(v * 10000) / 10000.0; }
}
