package org.assemblyengine.studio.kits;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import org.assemblyengine.studio.editor.AeEditor;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;

/// A kit's grid over a text that no tab holds, for what the grid does itself.
final class TextGrid {
  AeEditor text;
  KitDocument kit;
  KitEditor editor;
  String locked;
  private String saved;
  final List<String> reports = new ArrayList<>();

  /// A kit's document over a text, with no grid. Call it off the event thread.
  static TextGrid document(LanguageServer engine, Path file, String source) throws Exception {
    var opened = new TextGrid();
    onEdt(() -> {
      StudioTheme.install(Theme.DARK);
      opened.holdText(engine, file, source);
      return null;
    });
    return opened;
  }

  /// Call it off the event thread, and everything else here on it.
  static TextGrid open(LanguageServer engine, Path file, String source, String readOnly)
      throws Exception {
    var opened = document(engine, file, source);
    onEdt(() -> {
      opened.kit.onChange(() -> {
        if (opened.editor != null && opened.kit.reading() instanceof EngineKits.Grids now)
          opened.editor.show(now);
      });
      return null;
    });
    // As a pane does, the grid is made once the text has been read.
    awaitState(() -> opened.kit.reading() != null, "the kit to be read");
    onEdt(() -> {
      opened.editor =
          new KitEditor(
              opened.kit,
              (EngineKits.Grids) opened.kit.reading(),
              file,
              file.getFileName().toString(),
              readOnly,
              readOnly == null ? new EngineKits(engine) : null);
      return null;
    });
    return opened;
  }

  private void holdText(LanguageServer engine, Path file, String source) {
    saved = source;
    text = AeEditor.plainText(file, source);
    kit = new KitDocument(new Tab(), engine, reports::add);
    text.deferHistory(kit::history);
    text.area()
        .getDocument()
        .addDocumentListener(
            new DocumentListener() {
              public void insertUpdate(DocumentEvent event) {
                kit.textChanged();
              }

              public void removeUpdate(DocumentEvent event) {
                kit.textChanged();
              }

              public void changedUpdate(DocumentEvent event) {
                kit.textChanged();
              }
            });
  }

  String text() {
    return text.area().getText();
  }

  private final class Tab implements KitDocument.Text {
    @Override
    public String text() {
      return TextGrid.this.text();
    }

    @Override
    public String locked() {
      return locked;
    }

    @Override
    public boolean dirty() {
      return !saved.equals(TextGrid.this.text());
    }

    @Override
    public void paint(List<KitPainting.Edit> edits) {
      TextGrid.this.text.asStep(
          "Painting",
          () -> {
            for (var edit : edits.reversed())
              TextGrid.this.text.area().replaceRange(edit.text(), edit.start(), edit.end());
          });
    }
  }
}
