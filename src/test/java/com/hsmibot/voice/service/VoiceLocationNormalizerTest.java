package com.hsmibot.voice.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VoiceLocationNormalizerTest {
    @Test
    void mapsVietnameseAndEnglishRoomNamesToMapCodes() {
        assertEquals("tuan tra liv", VoiceLocationNormalizer.normalize("Tuần tra phòng khách"));
        assertEquals("kiem tra kit", VoiceLocationNormalizer.normalize("Kiểm tra nhà bếp"));
        assertEquals("di den pn1", VoiceLocationNormalizer.normalize("Đi đến phòng ngủ số một"));
        assertEquals("kiem tra pn2", VoiceLocationNormalizer.normalize("Kiểm tra phòng ngủ hai"));
        assertEquals("patrol liv", VoiceLocationNormalizer.normalize("Patrol living room"));
        assertEquals("check kit", VoiceLocationNormalizer.normalize("Check kitchen"));
        assertEquals("inspect pn1", VoiceLocationNormalizer.normalize("Inspect bedroom one"));
        assertEquals("inspect pn2", VoiceLocationNormalizer.normalize("Inspect PN2"));
    }

    @Test
    void matchesRoomCodeAgainstZoneNameOrKeyWithoutPartialWordMatches() {
        String transcript = VoiceLocationNormalizer.normalize("Tuần tra phòng khách");

        assertTrue(VoiceLocationNormalizer.containsLocation(transcript, "LIV"));
        assertTrue(VoiceLocationNormalizer.containsLocation(transcript, "Khu vực LIV"));
        assertFalse(VoiceLocationNormalizer.containsLocation(transcript, "KIT"));
        assertFalse(VoiceLocationNormalizer.containsLocation(transcript, "deliver"));
    }
}
