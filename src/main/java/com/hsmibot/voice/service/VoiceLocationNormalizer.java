package com.hsmibot.voice.service;

import java.text.Normalizer;
import java.util.List;
import java.util.Locale;

/** Normalizes spoken Vietnamese room names to the map's short zone keys. */
final class VoiceLocationNormalizer {
    private VoiceLocationNormalizer() {}

    static String normalize(String value) {
        String ascii = Normalizer.normalize(value == null ? "" : value, Normalizer.Form.NFD)
                .replaceAll("\\p{M}+", "")
                .replace('đ', 'd')
                .replace('Đ', 'D')
                .toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]+", " ")
                .trim();

        String numbered = (" " + ascii + " ")
                .replaceAll("\\bso\\s+mot\\b", "1")
                .replaceAll("\\bphong ngu mot\\b", "phong ngu 1")
                .replaceAll("\\bso\\s+hai\\b", "2")
                .replaceAll("\\bphong ngu hai\\b", "phong ngu 2")
                .replaceAll("\\bso\\s+(?=\\d)", "")
                .replaceAll("\\bphong ngu thu\\s+(\\d+)\\b", "phong ngu $1")
                .replaceAll("\\bthu\\s+hai\\b", "2")
                .trim();

        return (" " + numbered + " ")
                .replaceAll("\\b(?:phong khach|living room|livingroom|living)\\b", "liv")
                .replaceAll("\\b(?:phong bep|nha bep|bep|kitchen)\\b", "kit")
                .replaceAll("\\b(?:phong ngu (?:so )?(?:1|mot)|pn ?1|bedroom (?:number )?(?:1|one))\\b", "pn1")
                .replaceAll("\\b(?:phong ngu (?:so )?(?:2|hai)|pn ?2|bedroom (?:number )?(?:2|two))\\b", "pn2")
                .trim();
    }

    static boolean containsLocation(String normalizedTranscript, String targetNameOrKey) {
        String target = normalize(targetNameOrKey);
        if (target.isBlank()) return false;
        String paddedTranscript = " " + normalizedTranscript + " ";
        String paddedTarget = " " + target + " ";
        for (String areaCode : List.of("liv", "kit", "pn1", "pn2")) {
            if (paddedTarget.contains(" " + areaCode + " ")) {
                return paddedTranscript.contains(" " + areaCode + " ");
            }
        }
        return paddedTranscript.contains(" " + target + " ");
    }
}
