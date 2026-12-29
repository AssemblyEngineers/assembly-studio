package org.assemblyengine.studio.ui;

import java.awt.Component;
import java.awt.Dialog;
import java.awt.FileDialog;
import java.awt.Frame;
import java.awt.Window;
import java.nio.file.Path;
import java.util.Optional;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.SwingUtilities;
import javax.swing.filechooser.FileNameExtensionFilter;
import org.jspecify.annotations.Nullable;

/// File and folder choices use the native macOS panel and Swing elsewhere.
public final class FilePickers {
  private static final boolean MAC = System.getProperty("os.name", "").startsWith("Mac");
  private static final String DIRECTORIES = "apple.awt.fileDialogForDirectories";

  private FilePickers() {}

  public static Optional<Path> folder(
      @Nullable Component parent, String title, String result, @Nullable Path start) {
    return choose(parent, title, result, start, true, new String[0]);
  }

  public static Optional<Path> file(
      @Nullable Component parent,
      String title,
      String result,
      @Nullable Path start,
      String... extensions) {
    return choose(parent, title, result, start, false, extensions);
  }

  private static Optional<Path> choose(
      @Nullable Component parent,
      String title,
      String result,
      @Nullable Path start,
      boolean folders,
      String[] extensions) {
    if (MAC) return nativeChoice(parent, title, start, folders, extensions);
    var chooser = swingPicker(title, result, start, folders, extensions);
    return selected(chooser, chooser.showOpenDialog(parent));
  }

  private static Optional<Path> nativeChoice(
      @Nullable Component parent,
      String title,
      @Nullable Path start,
      boolean folders,
      String[] extensions) {
    var owner = owner(parent);
    var picker =
        owner instanceof Dialog dialog
            ? new FileDialog(dialog, title, FileDialog.LOAD)
            : new FileDialog(owner instanceof Frame frame ? frame : null, title, FileDialog.LOAD);
    if (owner != null) picker.setModalityType(Dialog.ModalityType.DOCUMENT_MODAL);
    if (start != null) picker.setDirectory(start.toString());
    if (extensions.length != 0) {
      picker.setFilenameFilter((folder, name) -> matchesExtension(name, extensions));
    }
    // The AWT peer only exposes this via a system property and reads it during setVisible.
    var previous = System.getProperty(DIRECTORIES);
    try {
      System.setProperty(DIRECTORIES, Boolean.toString(folders));
      picker.setVisible(true);
      var selected = picker.getFiles();
      return selected.length == 0
          ? Optional.empty()
          : Optional.of(selected[0].toPath().toAbsolutePath().normalize());
    } finally {
      picker.dispose();
      if (previous == null) System.clearProperty(DIRECTORIES);
      else System.setProperty(DIRECTORIES, previous);
    }
  }

  private static boolean matchesExtension(String name, String[] extensions) {
    int dot = name.lastIndexOf('.');
    if (dot <= 0) return false;
    int length = name.length() - dot - 1;
    for (var extension : extensions) {
      if (length == extension.length() && name.regionMatches(true, dot + 1, extension, 0, length))
        return true;
    }
    return false;
  }

  static JFileChooser swingPicker(
      String title, String result, @Nullable Path start, boolean folders, String... extensions) {
    var chooser =
        new JFileChooser(start == null ? null : start.toFile()) {
          @Override
          protected JDialog createDialog(@Nullable Component parent) {
            var dialog = super.createDialog(parent);
            if (owner(parent) != null) dialog.setModalityType(Dialog.ModalityType.DOCUMENT_MODAL);
            return dialog;
          }
        };
    chooser.setDialogType(JFileChooser.OPEN_DIALOG);
    chooser.setDialogTitle(title);
    chooser.setApproveButtonText(result);
    chooser.setFileSelectionMode(folders ? JFileChooser.DIRECTORIES_ONLY : JFileChooser.FILES_ONLY);
    if (extensions.length != 0) {
      chooser.setAcceptAllFileFilterUsed(false);
      chooser.setFileFilter(extensionFilter(extensions));
    }
    return chooser;
  }

  private static FileNameExtensionFilter extensionFilter(String[] extensions) {
    return new FileNameExtensionFilter(String.join(", ", extensions) + " files", extensions);
  }

  static Optional<Path> selected(JFileChooser chooser, int answer) {
    return answer == JFileChooser.APPROVE_OPTION && chooser.getSelectedFile() != null
        ? Optional.of(chooser.getSelectedFile().toPath().toAbsolutePath().normalize())
        : Optional.empty();
  }

  private static @Nullable Window owner(@Nullable Component parent) {
    return parent instanceof Window window
        ? window
        : parent == null ? null : SwingUtilities.getWindowAncestor(parent);
  }
}
