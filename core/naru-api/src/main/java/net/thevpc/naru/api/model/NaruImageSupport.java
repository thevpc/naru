package net.thevpc.naru.api.model;

import java.util.Base64;

/**
 * Helpers for the base64 images carried by {@link NaruMessage#getImages()}.
 *
 * <p>NARU stores raw base64 (without a data-URI prefix) so every provider serializer can
 * choose its own envelope. A caller may still supply a {@code data:<mime>;base64,...} URI;
 * these helpers strip that prefix and detect the common image MIME types from the first
 * decoded bytes, avoiding the old habit of labelling every attachment as JPEG.
 */
public final class NaruImageSupport {

    private NaruImageSupport() {
    }

    /** The raw base64 payload, with any data-URI prefix removed. */
    public static String rawBase64(String image) {
        if (image == null) {
            return "";
        }
        String s = image.trim();
        if (s.startsWith("data:")) {
            int comma = s.indexOf(',');
            if (comma >= 0) {
                return s.substring(comma + 1);
            }
        }
        return s;
    }

    /** The MIME type declared by a data URI, or detected from the image's magic bytes. */
    public static String mimeType(String image) {
        if (image == null) {
            return "image/jpeg";
        }
        String s = image.trim();
        if (s.startsWith("data:")) {
            int semi = s.indexOf(';');
            int comma = s.indexOf(',');
            int end = semi > 0 && (comma < 0 || semi < comma) ? semi : comma;
            if (end > 5) {
                String declared = s.substring(5, end).trim();
                if (!declared.isEmpty()) {
                    return declared;
                }
            }
        }
        String raw = rawBase64(s);
        if (raw.startsWith("iVBORw0KGgo")) return "image/png";
        if (raw.startsWith("/9j/")) return "image/jpeg";
        if (raw.startsWith("R0lGOD")) return "image/gif";
        if (raw.startsWith("UklGR")) return "image/webp";
        if (raw.startsWith("Qk0")) return "image/bmp";
        return detectByBytes(raw);
    }

    private static String detectByBytes(String raw) {
        try {
            int take = Math.min(raw.length(), 24);
            int len = take - (take % 4);
            if (len <= 0) return "image/jpeg";
            byte[] head = Base64.getDecoder().decode(raw.substring(0, len));
            if (head.length >= 8 && (head[0] & 0xFF) == 0x89
                    && head[1] == 'P' && head[2] == 'N' && head[3] == 'G') {
                return "image/png";
            }
            if (head.length >= 3 && (head[0] & 0xFF) == 0xFF
                    && (head[1] & 0xFF) == 0xD8 && (head[2] & 0xFF) == 0xFF) {
                return "image/jpeg";
            }
            if (head.length >= 4 && head[0] == 'G' && head[1] == 'I' && head[2] == 'F') {
                return "image/gif";
            }
            if (head.length >= 12 && head[0] == 'R' && head[1] == 'I' && head[2] == 'F' && head[3] == 'F'
                    && head[8] == 'W' && head[9] == 'E' && head[10] == 'B' && head[11] == 'P') {
                return "image/webp";
            }
        } catch (RuntimeException ignored) {
            // not base64 we can decode a prefix of: fall through to the historical default
        }
        return "image/jpeg";
    }
}
