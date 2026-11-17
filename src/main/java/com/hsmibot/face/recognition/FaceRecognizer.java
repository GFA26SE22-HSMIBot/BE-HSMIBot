package com.hsmibot.face.recognition;

import java.util.*;

/**
 * Identity over all evidence images of one step. A face votes KNOWN only above the similarity threshold with a
 * margin over the next person, UNKNOWN only when it resembles nobody; anything in between abstains. The step is
 * KNOWN/UNKNOWN only when every voting face agrees; no usable face, several faces in one image, an empty gallery or
 * conflicting votes stay UNVERIFIED. Thresholds are configurable and NOT calibrated on real Robot images.
 */
public final class FaceRecognizer {
    private FaceRecognizer() {}
    public record Thresholds(double knownMinSimilarity, double knownMinMargin, double unknownMaxSimilarity) {
        public Thresholds {
            if (!(0 < unknownMaxSimilarity && unknownMaxSimilarity < knownMinSimilarity && knownMinSimilarity <= 1
                    && 0 <= knownMinMargin && knownMinMargin < 1))
                throw new IllegalArgumentException("Face recognition thresholds need 0 < unknown < known <= 1 and 0 <= margin < 1");
        }
    }
    /** One READY gallery vector of a registered face profile. */
    public record Person(Long profileId, Long memberId, String name, float[] vector) {}
    /** One evidence image: an analysis, or the code of why it could not be analyzed. */
    public record ImageInput(long mediaId, FaceAiClient.Analysis analysis, String error) {}
    public record FaceVote(String decision, Long profileId, double similarity, double margin) {}
    public record ImageResult(long mediaId, int faces, int usableFaces, List<FaceVote> votes, String error) {}
    public record Result(String status, String reason, Person person, Double similarity, Double margin, List<ImageResult> images) {}

    public static Result recognize(List<ImageInput> inputs, List<Person> gallery, Thresholds t) {
        var images = new ArrayList<ImageResult>();
        int usable = 0; boolean crowded = false;
        var votes = new ArrayList<FaceVote>();
        for (var in : inputs) {
            if (in.analysis() == null) { images.add(new ImageResult(in.mediaId(), 0, 0, List.of(), in.error())); continue; }
            var faces = in.analysis().faces().stream().filter(FaceAiClient.Face::usable).toList();
            usable += faces.size(); crowded |= faces.size() > 1;
            var mine = gallery.isEmpty() ? List.<FaceVote>of() : faces.stream().map(f -> vote(f.embedding(), gallery, t)).toList();
            votes.addAll(mine);
            images.add(new ImageResult(in.mediaId(), in.analysis().faces().size(), faces.size(), mine, null));
        }
        if (images.stream().allMatch(i -> i.error() != null))
            return unverified(inputs.isEmpty() ? "NO_EVIDENCE" : images.getFirst().error(), images);
        if (usable == 0) return unverified("NO_USABLE_FACE", images);
        if (gallery.isEmpty()) return unverified("GALLERY_EMPTY", images);
        // Without tracking, one identity cannot be assigned to a frame that shows several people.
        if (crowded) return unverified("MULTIPLE_FACES", images);
        var decided = votes.stream().filter(v -> !"AMBIGUOUS".equals(v.decision())).toList();
        if (decided.isEmpty()) return unverified("AMBIGUOUS", images);
        var outcomes = new HashSet<String>();
        decided.forEach(v -> outcomes.add(v.decision() + ":" + v.profileId()));
        if (outcomes.size() > 1) return unverified("IDENTITY_INCONSISTENT", images);
        double best = decided.stream().mapToDouble(FaceVote::similarity).max().orElseThrow();
        if ("UNKNOWN".equals(decided.getFirst().decision())) return new Result("UNKNOWN", "NO_MATCH", null, round(best), null, images);
        Long id = decided.getFirst().profileId();
        var person = gallery.stream().filter(p -> p.profileId().equals(id)).findFirst().orElseThrow();
        double margin = decided.stream().mapToDouble(FaceVote::margin).min().orElseThrow();
        return new Result("KNOWN", "MATCH", person, round(best), round(margin), images);
    }

    private static Result unverified(String reason, List<ImageResult> images) {
        return new Result("UNVERIFIED", reason, null, null, null, images);
    }

    /** Best similarity per profile (several registered images each); margin is over the next different profile. */
    static FaceVote vote(float[] face, List<Person> gallery, Thresholds t) {
        var perProfile = new HashMap<Long, Double>();
        for (var p : gallery) perProfile.merge(p.profileId(), cosine(face, p.vector()), Math::max);
        var ranked = perProfile.entrySet().stream().sorted(Map.Entry.<Long, Double>comparingByValue().reversed()).toList();
        double best = ranked.getFirst().getValue();
        double second = ranked.size() > 1 ? ranked.get(1).getValue() : 0;
        if (best >= t.knownMinSimilarity() && best - second >= t.knownMinMargin())
            return new FaceVote("KNOWN", ranked.getFirst().getKey(), round(best), round(best - second));
        if (best <= t.unknownMaxSimilarity()) return new FaceVote("UNKNOWN", null, round(best), round(best - second));
        return new FaceVote("AMBIGUOUS", null, round(best), round(best - second));
    }

    public static double cosine(float[] a, float[] b) {
        double dot = 0;
        for (int i = 0; i < a.length; i++) dot += a[i] * (double) b[i];
        return dot; // both vectors are L2-normalized
    }
    private static double round(double v) { return Math.round(v * 10000) / 10000.0; }
}
