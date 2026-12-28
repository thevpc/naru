package net.thevpc.naru.api.model;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class NaruImageSupportTest {

    @Test
    void detectsCommonImageMimeTypesFromBase64Prefixes() {
        assertEquals("image/png", NaruImageSupport.mimeType("iVBORw0KGgoAAAANSUhEUg=="));
        assertEquals("image/jpeg", NaruImageSupport.mimeType("/9j/4AAQSkZJRgABAQ=="));
        assertEquals("image/gif", NaruImageSupport.mimeType("R0lGODlhAQABAIAAAAAAAP///yw="));
        assertEquals("image/webp", NaruImageSupport.mimeType("UklGRhIAAABXRUJQVlA4TAYAAAAvAAAAAAfQ//73v/+BiOh/AAA="));
    }

    @Test
    void dataUriPrefixesArePreservedAsMimeAndStrippedFromPayload() {
        assertEquals("image/webp", NaruImageSupport.mimeType("data:image/webp;base64,AAAA"));
        assertEquals("AAAA", NaruImageSupport.rawBase64("data:image/webp;base64,AAAA"));
    }

    @Test
    void unknownPayloadFallsBackToTheHistoricalJpegDefault() {
        assertEquals("image/jpeg", NaruImageSupport.mimeType("QUJD"));
    }
}
