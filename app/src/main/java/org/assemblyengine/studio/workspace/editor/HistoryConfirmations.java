package org.assemblyengine.studio.workspace.editor;

import java.awt.Component;
import java.awt.GraphicsEnvironment;
import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.documents.StudioDocument;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.jspecify.annotations.Nullable;

/// The questions a design undo asks before it drops later typing or a later change to a file.
///
/// Each question first checks the disk on the file worker, so an undo never offers to discard text
/// that is no longer what the file holds. That check answers on the event thread, possibly after
/// the editor closed: once [#close] has run, every late answer is [#UNDO_CANCELED] and no sheet is
/// shown.
final class HistoryConfirmations {
  /// What an undo says when the builder dismisses its confirmation: a choice, not a refusal.
  static final String UNDO_CANCELED = "Undo cancelled.";

  @FunctionalInterface
  private interface Check {
    void run() throws IOException;
  }

  private final StudioDocument.WorldSite site;
  private final EditorFileQueue queue;
  private final Function<Path, @Nullable String> savedText;
  private Consumer<DialogScaffold> present;
  private boolean closed;

  /// @param savedText gives an open file's saved text, or null when it is not open
  /// @param parent is the component a sheet opens over until [#onConfirmation] replaces that
  HistoryConfirmations(
      StudioDocument.WorldSite site,
      EditorFileQueue queue,
      Function<Path, @Nullable String> savedText,
      Component parent) {
    this.site = site;
    this.queue = queue;
    this.savedText = savedText;
    present =
        sheet -> {
          if (GraphicsEnvironment.isHeadless()) sheet.dismiss();
          else sheet.show(parent, "Undo design edit");
        };
  }

  /// Sets who shows each confirmation sheet, in place of opening it over the editor.
  void onConfirmation(Consumer<DialogScaffold> show) {
    present = show;
  }

  /// Drops every answer still to come: each one says the undo was cancelled.
  void close() {
    closed = true;
  }

  /// Asks before an undo also undoes the builder's later typing in `files`.
  void undo(
      String name,
      List<Path> files,
      DesignHistory.@Nullable CheckDiscard check,
      Consumer<@Nullable String> decision) {
    var saved = new HashMap<Path, @Nullable String>();
    for (var path : files) saved.put(path, savedText.apply(path));
    checkFirst(
        name,
        () -> {
          for (var path : files) {
            var document =
                site.world().isPresent()
                    ? StudioDocument.openWorld(site, path)
                    : StudioDocument.openInSite(site.root(), path);
            if (!document.text().equals(saved.get(path)))
              throw new IOException(path + " changed on disk. Your changes are kept.");
          }
          if (check != null) check.check(null);
        },
        decision,
        () -> {
          String paths = String.join(", ", files.stream().map(Path::toString).toList());
          var sheet =
              new DialogScaffold(DialogScaffold.Width.COMPACT, DialogScaffold.Risk.ORDINARY)
                  .heading("Undoing " + name + " also undoes your later typing in " + paths + ".")
                  .intro(
                      "While this site stays open, Redo restores both the design edit and your typing.")
                  .closeLabel("Cancel")
                  .cancelByDefault();
          ask(sheet, "Undo both", decision);
        });
  }

  /// Asks before an undo puts a file back and drops its later changes.
  void discard(
      String name,
      DesignHistory.Discard discard,
      DesignHistory.CheckDiscard check,
      Consumer<@Nullable String> decision) {
    checkFirst(
        name,
        () -> check.check(discard),
        decision,
        () -> {
          var sheet =
              new DialogScaffold(
                      DialogScaffold.Width.COMPACT, DialogScaffold.Risk.LOCAL_DESTRUCTIVE)
                  .heading(
                      "Undo "
                          + name
                          + " and put "
                          + discard.file()
                          + " back to how it was before it?")
                  .intro("Your later changes to " + discard.file() + " will be lost.")
                  .closeLabel("Cancel");
          ask(sheet, "Undo and discard later changes", decision);
        });
  }

  private void checkFirst(
      String name, Check check, Consumer<@Nullable String> decision, Runnable show) {
    queue.submit(deliver -> {
      String blocker = null;
      try {
        check.run();
      } catch (IOException refused) {
        blocker = "Undo " + name + ": " + refused.getMessage();
      } catch (RuntimeException failed) {
        blocker = "Studio couldn’t check the files for Undo " + name + ". Nothing changed.";
      }
      var reason = blocker;
      deliver.accept(
          SwingUtilities::invokeLater,
          () -> {
            if (closed || reason != null) {
              decision.accept(closed ? UNDO_CANCELED : reason);
              return;
            }
            show.run();
          });
    });
  }

  private void ask(DialogScaffold sheet, String confirm, Consumer<@Nullable String> decision) {
    sheet.onDismiss(() -> decision.accept(UNDO_CANCELED));
    var primary = sheet.primary(confirm);
    primary.setActionCommand("edit.undo-workspace-edit");
    primary.addActionListener(event -> {
      sheet.onDismiss(() -> {});
      sheet.dismiss();
      decision.accept(null);
    });
    present.accept(sheet);
  }
}
