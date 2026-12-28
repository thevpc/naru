package net.thevpc.naru.desktop.util;

import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Turns files explicitly attached in the composer into context for the outgoing prompt.
 *
 * <p>NARU's wire input is plain text, so attachments are inlined as labelled fenced blocks in
 * front of the user's message. The bounds keep an accidental huge or binary pick from becoming a
 * context overflow: text files only, with a per-file and per-message byte cap; larger files are
 * what the model's file tools are for.
 */
public final class MessageAttachments {

    public static final int MAX_FILES = 8;
    public static final int MAX_IMAGES = 4;
    public static final long MAX_FILE_BYTES = 128L * 1024L;
    public static final long MAX_TOTAL_BYTES = 256L * 1024L;
    public static final long MAX_IMAGE_BYTES = 10L * 1024L * 1024L;
    public static final long MAX_IMAGE_TOTAL_BYTES = 20L * 1024L * 1024L;

    private MessageAttachments() {
    }

    /** A user-facing reason why a selected file cannot be attached or sent. */
    public static final class AttachmentException extends Exception {
        public AttachmentException(String message) {
            super(message);
        }
    }

    /** Validate one file before it is added to the pending attachment list. */
    public static void validate(Path file) throws AttachmentException {
        if (file == null) {
            throw new AttachmentException("No file selected.");
        }
        Path normalized = file.toAbsolutePath().normalize();
        if (!Files.exists(normalized)) {
            throw new AttachmentException("File not found: " + normalized);
        }
        if (!Files.isRegularFile(normalized)) {
            throw new AttachmentException("Not a regular file: " + normalized);
        }
        long size;
        try {
            size = Files.size(normalized);
        } catch (IOException e) {
            throw new AttachmentException("Could not read " + normalized.getFileName() + ": " + e.getMessage());
        }
        if (size > MAX_FILE_BYTES) {
            throw new AttachmentException(normalized.getFileName() + " is " + humanBytes(size)
                    + "; attachments are limited to " + humanBytes(MAX_FILE_BYTES)
                    + ". Use the file read tools for larger files.");
        }
        readText(normalized);
    }

    /** Whether the path has a recognized image extension. */
    public static boolean isImageFile(Path file) {
        if (file == null) return false;
        String name = file.getFileName() == null ? "" : file.getFileName().toString().toLowerCase(Locale.ROOT);
        return name.endsWith(".png") || name.endsWith(".jpg") || name.endsWith(".jpeg")
                || name.endsWith(".gif") || name.endsWith(".webp") || name.endsWith(".bmp");
    }

    /**
     * Validate one attachment: images are checked as images, everything else as UTF-8 text.
     * The image branch is bounded separately because a 2 MB PNG is reasonable while 2 MB of
     * inlined text source is not.
     */
    public static void validateAttachment(Path file) throws AttachmentException {
        if (isImageFile(file)) {
            validateImage(file);
        } else {
            validate(file);
        }
    }

    public static void validateImage(Path file) throws AttachmentException {
        if (file == null) {
            throw new AttachmentException("No image selected.");
        }
        Path normalized = file.toAbsolutePath().normalize();
        if (!Files.exists(normalized)) {
            throw new AttachmentException("File not found: " + normalized);
        }
        if (!Files.isRegularFile(normalized)) {
            throw new AttachmentException("Not a regular file: " + normalized);
        }
        long size;
        try {
            size = Files.size(normalized);
        } catch (IOException e) {
            throw new AttachmentException("Could not read " + normalized.getFileName() + ": " + e.getMessage());
        }
        if (size == 0) {
            throw new AttachmentException(normalized.getFileName() + " is empty.");
        }
        if (size > MAX_IMAGE_BYTES) {
            throw new AttachmentException(normalized.getFileName() + " is " + humanBytes(size)
                    + "; images are limited to " + humanBytes(MAX_IMAGE_BYTES) + ".");
        }
        try {
            byte[] head = new byte[12];
            int n;
            try (java.io.InputStream in = Files.newInputStream(normalized)) {
                n = in.read(head);
            }
            if (!looksLikeImage(head, n)) {
                throw new AttachmentException(normalized.getFileName()
                        + " does not look like a valid image file.");
            }
        } catch (IOException e) {
            throw new AttachmentException("Could not read " + normalized.getFileName() + ": " + e.getMessage());
        }
    }

    private static boolean looksLikeImage(byte[] h, int n) {
        if (n < 3) return false;
        int b0 = h[0] & 0xFF, b1 = h[1] & 0xFF, b2 = h[2] & 0xFF;
        if (n >= 8 && b0 == 0x89 && h[1] == 'P' && h[2] == 'N' && h[3] == 'G') return true;
        if (b0 == 0xFF && b1 == 0xD8 && b2 == 0xFF) return true;
        if (h[0] == 'G' && h[1] == 'I' && h[2] == 'F') return true;
        if (n >= 12 && h[0] == 'R' && h[1] == 'I' && h[2] == 'F' && h[3] == 'F'
                && h[8] == 'W' && h[9] == 'E' && h[10] == 'B' && h[11] == 'P') return true;
        return h[0] == 'B' && h[1] == 'M';
    }

    public static List<Path> textAttachments(List<Path> files) {
        List<Path> out = new ArrayList<>();
        if (files != null) {
            for (Path p : files) {
                if (p != null && !isImageFile(p)) out.add(p);
            }
        }
        return out;
    }

    public static List<Path> imageAttachments(List<Path> files) {
        List<Path> out = new ArrayList<>();
        if (files != null) {
            for (Path p : files) {
                if (p != null && isImageFile(p)) out.add(p);
            }
        }
        return out;
    }

    /** Encode attached images as raw base64 for {@code NaruMessage.images}. */
    public static List<String> encodeImages(List<Path> images) throws AttachmentException {
        List<String> out = new ArrayList<>();
        if (images == null || images.isEmpty()) {
            return out;
        }
        if (images.size() > MAX_IMAGES) {
            throw new AttachmentException("At most " + MAX_IMAGES + " images can be attached to one message.");
        }
        long total = 0;
        for (Path raw : images) {
            validateImage(raw);
            Path file = raw.toAbsolutePath().normalize();
            try {
                long size = Files.size(file);
                total += size;
                if (total > MAX_IMAGE_TOTAL_BYTES) {
                    throw new AttachmentException("Attached images total more than "
                            + humanBytes(MAX_IMAGE_TOTAL_BYTES) + ". Remove an image and try again.");
                }
                out.add(java.util.Base64.getEncoder().encodeToString(Files.readAllBytes(file)));
            } catch (IOException e) {
                throw new AttachmentException("Could not read " + file.getFileName() + ": " + e.getMessage());
            }
        }
        return out;
    }

    /** Compose the final prompt: labelled file blocks followed by the typed message. */
    public static String compose(String userText, List<Path> files) throws AttachmentException {
        if (files == null || files.isEmpty()) {
            return userText == null ? "" : userText;
        }
        if (files.size() > MAX_FILES) {
            throw new AttachmentException("At most " + MAX_FILES + " files can be attached to one message.");
        }
        long total = 0;
        StringBuilder out = new StringBuilder();
        for (Path raw : files) {
            Path file = raw.toAbsolutePath().normalize();
            validate(file);
            String text = readText(file);
            long bytes = text.getBytes(StandardCharsets.UTF_8).length;
            total += bytes;
            if (total > MAX_TOTAL_BYTES) {
                throw new AttachmentException("Attached files total more than "
                        + humanBytes(MAX_TOTAL_BYTES) + ". Remove a file or use the file read tools.");
            }
            out.append("Attached file: ").append(file).append('\n');
            out.append("```").append(language(file)).append('\n');
            out.append(text);
            if (!text.isEmpty() && !text.endsWith("\n")) {
                out.append('\n');
            }
            out.append("```\n\n");
        }
        if (userText != null && !userText.isBlank()) {
            out.append(userText);
        } else {
            out.append("Review the attached files.");
        }
        return out.toString();
    }

    private static String readText(Path file) throws AttachmentException {
        byte[] bytes;
        try {
            long size = Files.size(file);
            if (size > MAX_FILE_BYTES) {
                throw new AttachmentException(file.getFileName() + " is " + humanBytes(size)
                        + "; attachments are limited to " + humanBytes(MAX_FILE_BYTES)
                        + ". Use the file read tools for larger files.");
            }
            bytes = Files.readAllBytes(file);
        } catch (IOException e) {
            throw new AttachmentException("Could not read " + file.getFileName() + ": " + e.getMessage());
        }
        for (byte b : bytes) {
            if (b == 0) {
                throw new AttachmentException(file.getFileName()
                        + " looks like a binary file; only text files can be attached.");
            }
        }
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(java.nio.ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException e) {
            throw new AttachmentException(file.getFileName()
                    + " is not valid UTF-8 text; only text files can be attached.");
        }
    }

    private static String language(Path file) {
        String name = file.getFileName().toString();
        int dot = name.lastIndexOf('.');
        if (dot < 0) {
            return "";
        }
        return switch (name.substring(dot + 1).toLowerCase(Locale.ROOT)) {
            case "java" -> "java";
            case "kt", "kts" -> "kotlin";
            case "py" -> "python";
            case "js", "mjs", "cjs" -> "javascript";
            case "ts", "tsx" -> "typescript";
            case "jsx" -> "jsx";
            case "rs" -> "rust";
            case "go" -> "go";
            case "c", "h" -> "c";
            case "cpp", "cc", "cxx", "hpp", "hxx" -> "cpp";
            case "cs" -> "csharp";
            case "rb" -> "ruby";
            case "php" -> "php";
            case "sh", "bash", "zsh", "fish" -> "bash";
            case "sql" -> "sql";
            case "json" -> "json";
            case "jsonc" -> "jsonc";
            case "xml", "pom" -> "xml";
            case "yaml", "yml" -> "yaml";
            case "toml" -> "toml";
            case "html", "htm" -> "html";
            case "css" -> "css";
            case "scss", "sass" -> "scss";
            case "md", "markdown" -> "markdown";
            case "tsv", "csv" -> "csv";
            case "properties", "ini", "conf", "cfg" -> "properties";
            case "gradle" -> "groovy";
            case "dockerfile" -> "dockerfile";
            default -> "";
        };
    }

    public static List<Path> normalizedDistinct(List<Path> paths) {
        List<Path> out = new ArrayList<>();
        if (paths == null) {
            return out;
        }
        for (Path p : paths) {
            if (p == null) continue;
            Path n = p.toAbsolutePath().normalize();
            if (!out.contains(n)) {
                out.add(n);
            }
        }
        return out;
    }

    private static String humanBytes(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024L * 1024L) return String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0);
        return String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0));
    }
}
