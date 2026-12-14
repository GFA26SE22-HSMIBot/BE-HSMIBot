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

        String canonicalStart = (" " + numbered + " ")
                .replaceAll("\\b(?:(?:di|quay|tro) )?ve (?:diem )?(?:start|bat dau|xuat phat)\\b", " di den start ")
                .trim();

        return (" " + canonicalStart + " ")
                .replaceAll("\\b(?:phong khach|living room|livingroom|living)\\b", "liv")
                .replaceAll("\\b(?:phong bep|nha bep|bep|kitchen)\\b", "kit")
                .replaceAll("\\b(?:wc|w c|nha ve sinh|phong ve sinh|ve sinh|toilet|bathroom|restroom)\\b", "wc")
                .replaceAll("\\b(?:phong ngu (?:so )?(?:1|mot)|pn ?1|bedroom (?:number )?(?:1|one))\\b", "pn1")
                .replaceAll("\\b(?:phong ngu (?:so )?(?:2|hai)|pn ?2|bedroom (?:number )?(?:2|two))\\b", "pn2")
                .trim();
    }

    static boolean containsLocation(String normalizedTranscript, String targetNameOrKey) {
        String target = normalize(targetNameOrKey);
        if (target.isBlank()) return false;
        String paddedTranscript = " " + normalizedTranscript + " ";
        String paddedTarget = " " + target + " ";
        if (List.of("ep start", "start", "diem bat dau", "diem xuat phat", "diem khoi hanh").contains(target)) {
            return List.of(" start ", " diem bat dau ", " diem xuat phat ", " diem khoi hanh ")
                    .stream().anyMatch(paddedTranscript::contains);
        }
        for (String areaCode : List.of("liv", "kit", "wc", "pn1", "pn2")) {
            if (paddedTarget.contains(" " + areaCode + " ")) {
                return paddedTranscript.contains(" " + areaCode + " ");
            }
        }
        return paddedTranscript.contains(" " + target + " ");
    }

    static boolean isGenericBedroom(String normalizedTranscript) {
        String value = " " + (normalizedTranscript == null ? "" : normalizedTranscript) + " ";
        boolean bedroom = value.contains(" phong ngu ") || value.contains(" bedroom ");
        return bedroom && !value.matches("(?s).*(?:\\bpn ?[12]\\b|\\bphong ngu (?:so )?[12]\\b|\\bbedroom (?:number )?(?:1|2|one|two)\\b).*");
    }

    static boolean isBedroomTarget(String targetNameOrKey) {
        String target = normalize(targetNameOrKey);
        return target.matches("(?s).*\\b(?:pn[12]|bedroom [12])\\b.*");
    }
}
