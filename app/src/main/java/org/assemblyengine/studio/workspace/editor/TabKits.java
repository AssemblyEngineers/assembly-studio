package org.assemblyengine.studio.workspace.editor;

import java.nio.file.Files;
import java.util.List;
import java.util.function.Consumer;
import org.assemblyengine.studio.kits.KitDocument;
import org.assemblyengine.studio.kits.KitPainting;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.workspace.editor.EditorPanel.Tab;
import org.jspecify.annotations.Nullable;

/// The kit documents of the editor's tabs. A tab of a `.aekit` file gets one when a grid first
/// shows it, and painted cells on their way into a tab's text count as its unsaved work, so what
/// needs that text waits for them here.
final class TabKits {
  // What a tab's file being deleted says, here and in the account of a restore.
  static final String WAS_DELETED = " was deleted.";
  static final String EDITS_KEPT = " Your edits are still open.";

  private final LanguageServer lsp;
  private final Consumer<String> report;

  /// @param report told why painted cells were given up
  TabKits(LanguageServer lsp, Consumer<String> report) {
    this.lsp = lsp;
    this.report = report;
  }

  KitDocument of(Tab tab, Runnable changed) {
    if (tab.kit == null) {
      tab.kit = new KitDocument(new TabText(tab, changed), lsp, report);
      tab.buffer.countComing(tab.kit::pending);
    }
    return tab.kit;
  }

  /// Runs `then` once no painted cell of `tabs` is on its way to a text, or `refused` with why some
  /// never got there.
  ///
  /// @return false when none is on its way, and the caller takes the step itself
  static boolean whenPainted(List<Tab> tabs, Runnable then, Consumer<String> refused) {
    for (var tab : tabs) {
      if (tab.kit == null) continue;
      boolean waits =
          tab.kit.after(
              () -> {
                if (!whenPainted(tabs, then, refused)) then.run();
              },
              refused);
      if (waits) return true;
    }
    return false;
  }

  private static final class TabText implements KitDocument.Text {
    private final Tab tab;
    private final Runnable changed;

    TabText(Tab tab, Runnable changed) {
      this.tab = tab;
      this.changed = changed;
    }

    @Override
    public String text() {
      return tab.buffer.text();
    }

    @Override
    public @Nullable String locked() {
      if (tab.readOnlyReason() != null) return tab.readOnlyReason();
      return tab.editor.area().isEditable() ? null : "This file takes no edits now.";
    }

    @Override
    public void paint(List<KitPainting.Edit> edits) {
      change("Painting", edits);
    }

    @Override
    public void change(String step, List<KitPainting.Edit> edits) {
      var area = tab.editor.area();
      // A row is replaced whole, which would carry a caret or a selection in it to the row's end.
      int dot = moved(area.getCaret().getDot(), edits);
      int mark = moved(area.getCaret().getMark(), edits);
      tab.editor.asStep(
          step,
          () -> {
            // From the last, so that the offsets of the earlier edits still hold.
            for (var edit : edits.reversed())
              area.replaceRange(edit.text(), edit.start(), edit.end());
          });
      if (area.getCaret().getDot() != dot || area.getCaret().getMark() != mark) {
        area.setCaretPosition(mark);
        area.moveCaretPosition(dot);
      }
      changed.run();
    }

    /// Where the offset `at` of the text is once `edits` are made: a row keeps its width, so a
    /// place in one stays on its cell.
    private static int moved(int at, List<KitPainting.Edit> edits) {
      int shift = 0;
      for (var edit : edits) {
        if (at < edit.start()) break;
        if (at < edit.end())
          return edit.start() + shift + Math.min(at - edit.start(), edit.text().length());
        shift += edit.text().length() - (edit.end() - edit.start());
      }
      return at + shift;
    }

    @Override
    public boolean dirty() {
      return tab.buffer.textDirty();
    }

    @Override
    public boolean saving() {
      return tab.saving();
    }

    @Override
    public @Nullable String notice() {
      // The tab's path is relative to the site; the document's is the file on disk.
      var file = tab.buffer.document().path();
      var name = tab.editor.file().getFileName().toString();
      var kept = tab.buffer.textDirty() ? EDITS_KEPT : " The grid is still open.";
      if (Files.notExists(file)) return name + WAS_DELETED + kept;
      if (tab.unreadable()) return name + " can’t be read." + kept;
      return tab.buffer.conflict() == null
          ? null
          : name + " changed on disk. Open it as text to compare or reload.";
    }
  }
}
