package com.hsmibot.face.live;

import com.hsmibot.face.recognition.FaceRecognizer;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;

class LiveFaceMatcherTest {
    private static final FaceRecognizer.Thresholds T = new FaceRecognizer.Thresholds(0.45, 0.08, 0.25);

    private static float[] vec(float... values) {
        double norm = 0;
        for (float v : values) norm += v * v;
        norm = Math.sqrt(norm);
        float[] out = new float[values.length];
        for (int i = 0; i < values.length; i++) out[i] = (float) (values[i] / norm);
        return out;
    }

    @Test void knownMemberWhenSimilarityAndMarginPass() {
        var probe = vec(1, 0, 0, 0);
        var gallery = List.of(
                new LiveGalleryEntry("MEMBER", 10L, "Anna", vec(0.95f, 0.05f, 0, 0)),
                new LiveGalleryEntry("VISITOR", 2L, "Guest", vec(0, 1, 0, 0)));
        // Build nearly identical vectors in 512-d by padding
        float[] a = new float[512]; a[0] = 1; normalize(a);
        float[] b = a.clone(); b[1] = 0.01f; normalize(b);
        float[] c = new float[512]; c[2] = 1; normalize(c);
        gallery = List.of(new LiveGalleryEntry("MEMBER", 10L, "Anna", b),
                new LiveGalleryEntry("VISITOR", 2L, "Guest", c));
        var r = LiveFaceMatcher.match(a, gallery, T);
        assertThat(r.status()).isEqualTo("KNOWN");
        assertThat(r.subject().subjectId()).isEqualTo(10L);
    }

    @Test void visitorWhenBestMatchIsVisitor() {
        float[] a = new float[512]; a[0] = 1; normalize(a);
        float[] v = a.clone(); v[1] = 0.01f; normalize(v);
        float[] m = new float[512]; m[3] = 1; normalize(m);
        var gallery = List.of(
                new LiveGalleryEntry("VISITOR", 7L, "Courier", v),
                new LiveGalleryEntry("MEMBER", 1L, "Bob", m));
        var r = LiveFaceMatcher.match(a, gallery, T);
        assertThat(r.status()).isEqualTo("VISITOR");
        assertThat(r.subject().displayName()).isEqualTo("Courier");
    }

    @Test void unknownWhenFarFromEveryone() {
        float[] a = new float[512]; a[0] = 1; normalize(a);
        float[] other = new float[512]; other[100] = 1; normalize(other);
        var gallery = List.of(new LiveGalleryEntry("MEMBER", 1L, "Bob", other));
        var r = LiveFaceMatcher.match(a, gallery, T);
        assertThat(r.status()).isEqualTo("UNKNOWN");
    }

    @Test void unverifiedWhenGalleryEmpty() {
        float[] a = new float[512]; a[0] = 1; normalize(a);
        assertThat(LiveFaceMatcher.match(a, List.of(), T).status()).isEqualTo("UNVERIFIED");
    }

    private static void normalize(float[] v) {
        double n = 0;
        for (float x : v) n += x * x;
        n = Math.sqrt(n);
        for (int i = 0; i < v.length; i++) v[i] = (float) (v[i] / n);
    }
}
