package net.thevpc.naru.desktop.ui;

import net.thevpc.naru.desktop.model.NaruSessionModel;
import net.thevpc.naru.desktop.support.TestHosts;
import net.thevpc.naru.desktop.util.EDT;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.io.NPath;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.SwingUtilities;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InputPaneAttachmentTest {

    @TempDir
    Path dir;
    private NaruSessionModel session;
    private InputPane pane;

    @BeforeAll
    static void requireNuts() {
        Nuts.require();
    }

    @BeforeEach
    void setUp() throws Exception {
        EDT.setStrict(true);
        onEdt(() -> {
            session = new NaruSessionModel(() -> null,
                    NPath.ofTempFolder("naru-input-attachments-" + System.nanoTime()), TestHosts.newHost());
            pane = new InputPane(session, () -> { });
        });
    }

    @AfterEach
    void tearDown() throws Exception {
        onEdt(() -> {
            if (pane != null) pane.dispose();
            pane = null;
            session = null;
        });
        EDT.setStrict(false);
    }

    @Test
    void attachingFilesUpdatesTheButtonAndListAndCanRemoveThem() throws Exception {
        Path notes = dir.resolve("notes.txt");
        Files.writeString(notes, "hello");
        onEdt(() -> {
            assertNull(pane.addAttachment(notes));
            assertEquals(1, pane.attachmentCount());
            assertEquals(List.of("notes.txt"), pane.attachmentNames());
            assertEquals("1", pane.attachmentButtonText());
            // same file via a different spelling is not attached twice
            assertNull(pane.addAttachment(dir.resolve(".").resolve("notes.txt")));
            assertEquals(1, pane.attachmentCount());
            pane.removeAttachment(0);
            assertEquals(0, pane.attachmentCount());
            assertEquals("", pane.attachmentButtonText());
        });
    }

    @Test
    void binaryAndMissingFilesAreRefusedWithoutChangingTheList() throws Exception {
        Path binary = dir.resolve("blob.bin");
        Files.write(binary, new byte[]{1, 0, 2});
        onEdt(() -> {
            String err = pane.addAttachment(binary);
            assertNotNull(err);
            assertTrue(err.contains("binary"), err);
            assertEquals(0, pane.attachmentCount());
            String missing = pane.addAttachment(dir.resolve("nope.txt"));
            assertNotNull(missing);
            assertTrue(missing.contains("not found"), missing);
        });
    }

    @Test
    void imagesAreAcceptedByTheSameAttachmentList() throws Exception {
        Path png = dir.resolve("pixel.png");
        Files.write(png, new byte[]{(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A});
        onEdt(() -> {
            assertNull(pane.addAttachment(png));
            assertEquals(1, pane.attachmentCount());
            assertEquals(List.of("pixel.png"), pane.attachmentNames());
            pane.removeAttachment(0);
            assertEquals(0, pane.attachmentCount());
        });
    }

    private static void onEdt(ThrowingRunnable body) throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            try {
                body.run();
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
    }

    interface ThrowingRunnable {
        void run() throws Exception;
    }
}
