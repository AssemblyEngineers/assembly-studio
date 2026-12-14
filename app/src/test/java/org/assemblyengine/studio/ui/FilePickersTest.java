package org.assemblyengine.studio.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JFileChooser;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;

class FilePickersTest {
  @Test
  void swingPickerReturnsTheApprovedFileAndIgnoresASelectionOnCancel() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var chooser =
          FilePickers.swingPicker("Choose servers file", "Open servers file", null, false, "json");
      assertEquals(JFileChooser.OPEN_DIALOG, chooser.getDialogType());
      assertEquals("Choose servers file", chooser.getDialogTitle());
      assertEquals(JFileChooser.FILES_ONLY, chooser.getFileSelectionMode());
      assertEquals("Open servers file", chooser.getApproveButtonText());
      assertFalse(chooser.getFileFilter().accept(Path.of("world.zip").toFile()));
      assertTrue(chooser.getFileFilter().accept(Path.of("servers.JSON").toFile()));
      var path = Path.of("servers.json").toAbsolutePath();
      chooser.setSelectedFile(path.toFile());
      var answer = new AtomicReference<Optional<Path>>();
      chooser.addActionListener(event ->
          answer.set(
              FilePickers.selected(
                  chooser,
                  JFileChooser.APPROVE_SELECTION.equals(event.getActionCommand())
                      ? JFileChooser.APPROVE_OPTION
                      : JFileChooser.CANCEL_OPTION)));
      chooser.approveSelection();
      assertEquals(Optional.of(path), answer.get());
      chooser.cancelSelection();
      assertEquals(Optional.empty(), answer.get());
    });
  }

  @Test
  void swingFolderPickerSelectsDirectories() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var chooser = FilePickers.swingPicker("Open site", "Open site", null, true);
      assertEquals(JFileChooser.DIRECTORIES_ONLY, chooser.getFileSelectionMode());
      assertEquals("Open site", chooser.getApproveButtonText());
    });
  }
}
