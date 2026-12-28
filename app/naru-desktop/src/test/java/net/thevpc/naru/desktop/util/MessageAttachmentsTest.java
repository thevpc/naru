package net.thevpc.naru.desktop.util;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MessageAttachmentsTest {

    @TempDir
    Path dir;

    @Test
    void aTextFileIsInlinedWithItsPathLanguageAndTheTypedMessage() throws Exception {
        Path file = dir.resolve("Main.java");
        Files.writeString(file, "class Main {}\n", StandardCharsets.UTF_8);
        String composed = MessageAttachments.compose("Explain this file.", List.of(file));
        assertTrue(composed.contains("Attached file: " + file.toAbsolutePath().normalize()), composed);
        assertTrue(composed.contains("```java\nclass Main {}\n```"), composed);
        assertTrue(composed.endsWith("Explain this file."), composed);
    }

    @Test
    void anAttachmentOnlySendStillProducesAUsablePrompt() throws Exception {
        Path file = dir.resolve("notes.txt");
        Files.writeString(file, "remember this\n");
        String composed = MessageAttachments.compose("", List.of(file));
        assertTrue(composed.contains("remember this\n"));
        assertTrue(composed.endsWith("Review the attached files."), composed);
        assertFalse(composed.contains("Attached file: null"));
    }

    @Test
    void binaryFilesAreRefusedWithAreason() throws Exception {
        Path file = dir.resolve("image.bin");
        Files.write(file, new byte[]{1, 2, 0, 3});
        MessageAttachments.AttachmentException error = assertThrows(
                MessageAttachments.AttachmentException.class, () -> MessageAttachments.compose("look", List.of(file)));
        assertTrue(error.getMessage().contains("binary"), error.getMessage());
    }

    @Test
    void oversizedFilesAreRefusedWithTheLimitNamed() throws Exception {
        Path file = dir.resolve("huge.txt");
        Files.write(file, new byte[(int) MessageAttachments.MAX_FILE_BYTES + 1]);
        MessageAttachments.AttachmentException error = assertThrows(
                MessageAttachments.AttachmentException.class, () -> MessageAttachments.compose("look", List.of(file)));
        assertTrue(error.getMessage().contains("128.0 KB"), error.getMessage());
        assertTrue(error.getMessage().contains("file read tools"), error.getMessage());
    }

    @Test
    void attachmentCountIsBounded() throws Exception {
        Path file = dir.resolve("one.txt");
        Files.writeString(file, "x");
        List<Path> tooMany = java.util.Collections.nCopies(MessageAttachments.MAX_FILES + 1, file);
        MessageAttachments.AttachmentException error = assertThrows(
                MessageAttachments.AttachmentException.class,
                () -> MessageAttachments.compose("look", tooMany));
        assertTrue(error.getMessage().contains("At most"), error.getMessage());
    }

    @Test
    void duplicatePathsCollapseAfterNormalization() {
        Path file = dir.resolve("a.txt");
        assertEquals(1, MessageAttachments.normalizedDistinct(List.of(
                file, dir.resolve(".").resolve("a.txt"), file.toAbsolutePath())).size());
    }

    @Test
    void anImageIsValidatedByItsSignatureAndEncodedAsRawBase64() throws Exception {
        Path png = dir.resolve("pixel.png");
        byte[] bytes = new byte[]{(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0};
        Files.write(png, bytes);
        assertTrue(MessageAttachments.isImageFile(png));
        MessageAttachments.validateAttachment(png);
        assertEquals(List.of(java.util.Base64.getEncoder().encodeToString(bytes)),
                MessageAttachments.encodeImages(List.of(png)));
        assertEquals(List.of(png), MessageAttachments.imageAttachments(List.of(png)));
    }

    @Test
    void aFakeImageExtensionIsRefused() throws Exception {
        Path png = dir.resolve("not-really.png");
        Files.writeString(png, "this is text");
        MessageAttachments.AttachmentException error = assertThrows(
                MessageAttachments.AttachmentException.class,
                () -> MessageAttachments.validateAttachment(png));
        assertTrue(error.getMessage().contains("valid image"), error.getMessage());
    }

    @Test
    void imageCountIsBounded() throws Exception {
        Path png = dir.resolve("p.png");
        Files.write(png, new byte[]{(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A});
        List<Path> tooMany = java.util.Collections.nCopies(MessageAttachments.MAX_IMAGES + 1, png);
        MessageAttachments.AttachmentException error = assertThrows(
                MessageAttachments.AttachmentException.class,
                () -> MessageAttachments.encodeImages(tooMany));
        assertTrue(error.getMessage().contains("At most"), error.getMessage());
    }
}
