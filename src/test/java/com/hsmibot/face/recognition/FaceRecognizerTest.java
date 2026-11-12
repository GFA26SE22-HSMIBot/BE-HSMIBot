package com.hsmibot.face.recognition;

import com.hsmibot.face.recognition.FaceAiClient.Analysis;
import com.hsmibot.face.recognition.FaceAiClient.Face;
import com.hsmibot.face.recognition.FaceRecognizer.*;
import com.hsmibot.workflow.mqtt.MqttContract;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

/** Identity rules over synthetic unit vectors: decisions, abstention and the evidence wire shape. */
class FaceRecognizerTest {
    static final Thresholds T = new Thresholds(0.45, 0.08, 0.25);
    static final String FP = "0123456789abcdef01234567";

    /** Unit vector with cosine {@code c} to {@code axis}; the remainder lies on {@code rest}. */
    static float[] near(int axis, double c, int rest) {
        var v = new float[512];
        v[axis] = (float) c; v[rest] = (float) Math.sqrt(1 - c * c);
        return v;
    }
    static float[] near(int axis, double c) { return near(axis, c, 511); }
    static Face face(float[] v) { return new Face(List.of(10, 10, 120, 120), 0.9, v != null, 0.8, List.of(), v); }
    static Face lowQuality() { return new Face(List.of(10, 10, 20, 20), 0.6, false, 0.2, List.of("TOO_SMALL"), null); }
    static ImageInput image(long id, Face... faces) { return new ImageInput(id, new Analysis(FP, 640, 480, List.of(faces)), null); }
    static final Person ANNA = new Person(1L, 11L, "Anna", near(0, 1)), BINH = new Person(2L, 12L, "Binh", near(1, 1));
    static final List<Person> GALLERY = List.of(ANNA, BINH, new Person(1L, 11L, "Anna", near(0, 0.95, 510)));

    @Test void agreeingFramesOfOneRegisteredPersonAreKnown() {
        var r = FaceRecognizer.recognize(List.of(image(71, face(near(0, 0.8))), image(72, face(near(0, 0.6)))), GALLERY, T);
        assertThat(r.status()).isEqualTo("KNOWN"); assertThat(r.person().profileId()).isEqualTo(1L);
        assertThat(r.similarity()).isEqualTo(0.8); assertThat(r.margin()).isGreaterThanOrEqualTo(0.08);
    }
    @Test void anAmbiguousSideViewAbstainsInsteadOfOverruling() {
        var r = FaceRecognizer.recognize(List.of(image(71, face(near(0, 0.7))), image(72, face(near(0, 0.35)))), GALLERY, T);
        assertThat(r.status()).isEqualTo("KNOWN");
        assertThat(r.images().get(1).votes().getFirst().decision()).isEqualTo("AMBIGUOUS");
    }
    @Test void aClearFaceResemblingNobodyIsUnknown() {
        var r = FaceRecognizer.recognize(List.of(image(71, face(near(5, 1)))), GALLERY, T);
        assertThat(r.status()).isEqualTo("UNKNOWN"); assertThat(r.reason()).isEqualTo("NO_MATCH"); assertThat(r.person()).isNull();
    }
    @Test void closeToTwoPeopleOrBetweenThresholdsIsUnverified() {
        var both = new float[512]; both[0] = 0.6f; both[1] = 0.6f; both[511] = (float) Math.sqrt(1 - 0.72);
        assertThat(FaceRecognizer.recognize(List.of(image(71, face(both))), GALLERY, T).reason()).isEqualTo("AMBIGUOUS");
        assertThat(FaceRecognizer.recognize(List.of(image(71, face(near(0, 0.35)))), GALLERY, T).status()).isEqualTo("UNVERIFIED");
    }
    @Test void conflictingFramesNeverPickTheHighestConfidence() {
        var twoPeople = FaceRecognizer.recognize(List.of(image(71, face(near(0, 0.9))), image(72, face(near(1, 0.5)))), GALLERY, T);
        assertThat(twoPeople.status()).isEqualTo("UNVERIFIED"); assertThat(twoPeople.reason()).isEqualTo("IDENTITY_INCONSISTENT");
        var knownAndStranger = FaceRecognizer.recognize(List.of(image(71, face(near(0, 0.9))), image(72, face(near(7, 1)))), GALLERY, T);
        assertThat(knownAndStranger.reason()).isEqualTo("IDENTITY_INCONSISTENT");
    }
    @Test void severalFacesInOneImageAreNotGivenOneIdentity() {
        var r = FaceRecognizer.recognize(List.of(image(71, face(near(0, 0.9)), face(near(9, 1)))), GALLERY, T);
        assertThat(r.status()).isEqualTo("UNVERIFIED"); assertThat(r.reason()).isEqualTo("MULTIPLE_FACES");
        assertThat(r.images().getFirst().votes()).hasSize(2);
    }
    @Test void noUsableFaceEmptyGalleryAndUnavailableAiAreUnverifiedNotUnknown() {
        assertThat(FaceRecognizer.recognize(List.of(image(71), image(72, lowQuality())), GALLERY, T).reason()).isEqualTo("NO_USABLE_FACE");
        assertThat(FaceRecognizer.recognize(List.of(image(71, face(near(5, 1)))), List.of(), T).reason()).isEqualTo("GALLERY_EMPTY");
        var down = FaceRecognizer.recognize(List.of(new ImageInput(71, null, "AI_UNAVAILABLE")), GALLERY, T);
        assertThat(down.status()).isEqualTo("UNVERIFIED"); assertThat(down.reason()).isEqualTo("AI_UNAVAILABLE");
        var partial = FaceRecognizer.recognize(List.of(new ImageInput(71, null, "EVIDENCE_UNREADABLE"), image(72, face(near(1, 0.9)))), GALLERY, T);
        assertThat(partial.status()).isEqualTo("KNOWN"); assertThat(partial.person().profileId()).isEqualTo(2L);
        assertThat(FaceRecognizer.recognize(List.of(), GALLERY, T).reason()).isEqualTo("NO_EVIDENCE");
    }
    @Test void thresholdsMustBeOrdered() {
        assertThatThrownBy(() -> new Thresholds(0.2, 0.1, 0.3)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Thresholds(0.5, 1.0, 0.2)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test void aiResponsesAreParsedStrictlyAndEmbeddingsRoundTrip() {
        var client = new FaceAiClient("", 1000, 1000, new JsonMapper());
        assertThat(client.configured()).isFalse();
        assertThatThrownBy(() -> client.analyze(new byte[]{1}, "image/jpeg")).hasMessage("AI_NOT_CONFIGURED");
        var vector = Base64.getEncoder().encodeToString(FaceAiClient.encode(near(3, 1)));
        var ok = "{\"model\":{\"fingerprint\":\"" + FP + "\"},\"image\":{\"width\":640,\"height\":480},\"faces\":[{\"bbox\":[1,2,90,90],"
                + "\"det_score\":0.91,\"quality\":{\"passed\":true,\"score\":0.7,\"reasons\":[]},\"embedding\":\"" + vector + "\"},"
                + "{\"bbox\":[1,2,20,20],\"det_score\":0.6,\"quality\":{\"passed\":false,\"score\":0.2,\"reasons\":[\"TOO_SMALL\"]},\"embedding\":null}]}";
        var analysis = client.parse(ok.getBytes());
        assertThat(analysis.fingerprint()).isEqualTo(FP);
        assertThat(analysis.faces().getFirst().usable()).isTrue(); assertThat(analysis.faces().get(1).usable()).isFalse();
        assertThat(FaceRecognizer.cosine(analysis.faces().getFirst().embedding(), near(3, 1))).isCloseTo(1.0, within(1e-6));
        for (var bad : List.of(ok.replace(FP, "short"), ok.replace("0.91", "1.5"), ok.replace(vector, "AAAA"), "[]", "{"))
            assertThatThrownBy(() -> client.parse(bad.getBytes())).as(bad).hasMessage("AI_UNAVAILABLE");
        assertThatThrownBy(() -> new FaceAiClient("http://ai.internal/v1?x", 1000, 1000, new JsonMapper())).isInstanceOf(IllegalStateException.class);
        var enrolled = "{\"ok\":true,\"model\":{\"fingerprint\":\"" + FP + "\"},\"embeddings\":[\"" + vector + "\",\"" + vector + "\",\"" + vector + "\",\"" + vector + "\",\"" + vector + "\"]}";
        var parsed = client.parseEnrollment(200, enrolled.getBytes());
        assertThat(parsed.embeddings()).hasSize(5);
        assertThat(parsed.fingerprint()).isEqualTo(FP);
        var rejected = "{\"ok\":false,\"slot\":1,\"code\":\"FACE_NOT_FRONTAL\",\"message\":\"Ảnh 1: ảnh gốc phải chính diện, nhìn thẳng.\"}";
        assertThatThrownBy(() -> client.parseEnrollment(400, rejected.getBytes()))
                .isInstanceOf(FaceAiClient.RejectedException.class)
                .hasMessageContaining("Ảnh 1");
        assertThatThrownBy(() -> client.parseEnrollment(400, "{\"ok\":false,\"slot\":1,\"code\":\"OTHER\",\"message\":\"Ảnh 1: không rõ.\"}".getBytes()))
                .isInstanceOf(FaceAiClient.UnavailableException.class);
    }

    @Test void evidenceOutputIsAdditiveAndStrict() {
        var json = new JsonMapper();
        var base = "{\"action\":\"ANALYZE_VISION\",\"mode\":\"PERSON_DETECTION\",\"detected\":true,\"count\":1,\"max_confidence\":0.9,"
                + "\"recognition_status\":null,\"person_id\":null,\"unknown_person\":null";
        var evidence = ",\"evidence\":{\"capture_mode\":\"BEST_SHOT\",\"face_status\":\"USABLE_FACE\",\"frames\":12,"
                + "\"media\":[{\"media_id\":71,\"size_bytes\":51234,\"face_count\":1,\"face_score\":0.86}]}}";
        assertThat(MqttContract.successAction(json.readTree(base + "}"))).isEqualTo("ANALYZE_VISION");
        assertThat(MqttContract.successAction(json.readTree(base + evidence))).isEqualTo("ANALYZE_VISION");
        var nobody = base.replace("\"detected\":true,\"count\":1,\"max_confidence\":0.9", "\"detected\":false,\"count\":0,\"max_confidence\":null");
        assertThat(MqttContract.successAction(json.readTree(nobody + ",\"evidence\":null}"))).isEqualTo("ANALYZE_VISION");
        for (var bad : List.of(base + ",\"evidence\":null}", nobody + evidence, base.replace("PERSON_DETECTION", "FACE_DETECTION") + evidence,
                base + evidence.replace("BEST_SHOT", "BURST"), base + evidence.replace("USABLE_FACE", "KNOWN"),
                base + evidence.replace("\"media_id\":71", "\"media_id\":0"), base + evidence.replace("0.86", "1.2"),
                base + evidence.replace("\"face_count\":1,", ""), base + evidence.replace("[{", "[{\"jpeg\":\"x\",\"media_id\":7,\"size_bytes\":1,\"face_count\":0,\"face_score\":null},{"),
                base + evidence.replace("]}}", ",{\"media_id\":71,\"size_bytes\":1,\"face_count\":0,\"face_score\":null}]}}")))
            assertThat(MqttContract.successAction(json.readTree(bad))).as(bad).isNull();
    }
}
