package org.assemblyengine.studio.workspace.editor;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.editor.AeEditor;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.serve.WorkspaceEdit.Position;
import org.assemblyengine.studio.workspace.editor.EditorPanel.CaretSelection;
import org.assemblyengine.studio.workspace.editor.EditorPanel.Tab;
import org.jspecify.annotations.Nullable;

/// What the status line and the Inspector learn from the caret of the selected file: its line and
/// column, the element under it, and which file is selected.
///
/// A design edit or a reload translates the caret along with the text. That is no navigation, so no
/// element is published while the editing state says text is being replaced.
final class CaretReport {
  private final Supplier<Tab> selected;
  private final LanguageServer lsp;
  private final EditorEditingState editing;
  private final BooleanSupplier comparing;
  private final Runnable placeChanged;
  private Consumer<String> position;
  private BiConsumer<String, CaretSelection> elementAtCaret = (name, source) -> {};
  private LongSupplier elementSelection = () -> 0;
  private Consumer<@Nullable Path> selectedFile = file -> {};

  /// @param comparing says whether a comparison covers the files, which hides the caret
  /// @param placeChanged is told on every report, which is more often than the place changes
  /// @param initialPosition receives positions until [#reportPositionTo] replaces it
  CaretReport(
      Supplier<Tab> selected,
      LanguageServer lsp,
      EditorEditingState editing,
      BooleanSupplier comparing,
      Runnable placeChanged,
      Consumer<String> initialPosition) {
    this.selected = selected;
    this.lsp = lsp;
    this.editing = editing;
    this.comparing = comparing;
    this.placeChanged = placeChanged;
    position = initialPosition;
  }

  /// Coordinates have a separate status slot from editor outcomes and refusals.
  void reportPositionTo(Consumer<String> next) {
    position = next;
    publishPosition();
  }

  /// Reports the element at the caret on a move or an explicit reveal. The name can be null.
  void onElementAtCaret(
      LongSupplier selectionRevision, BiConsumer<String, CaretSelection> listener) {
    elementSelection = selectionRevision;
    elementAtCaret = listener;
  }

  /// The revision of the selection the element listener's owner made last.
  long elementSelection() {
    return elementSelection.getAsLong();
  }

  void onSelectedFile(Consumer<@Nullable Path> listener) {
    selectedFile = listener;
    listener.accept(currentFile());
  }

  void selectedFileChanged() {
    selectedFile.accept(currentFile());
  }

  /// The file of the selected tab, or null when no file is open.
  @Nullable Path currentFile() {
    var tab = selected.get();
    return tab == null ? null : tab.editor.file();
  }

  /// A comparison hides the source caret; leaving it shows the caret's place again.
  void comparisonCaretVisibilityChanged() {
    if (comparing.getAsBoolean()) position.accept("");
    else publishPosition();
  }

  /// Reports the caret position and the element under it for the selected tab.
  ///
  /// @param select whether the element under the caret is published as followed
  void caretMoved(boolean select) {
    placeChanged.run();
    publishPosition();
    var tab = selected.get();
    if (tab == null) {
      elementAtCaret.accept(null, CaretSelection.FOLLOW);
      return;
    }
    var element = caretElement(tab);
    var crumb = breadcrumb(fileName(tab.editor.file()), element);
    tab.crumb.setText(crumb);
    tab.crumb.setToolTipText(crumb);
    tab.crumb.getAccessibleContext().setAccessibleName(crumb);
    if (select) publishElement(element, CaretSelection.FOLLOW);
  }

  /// Publishes the element at a tab's caret after a reveal, which may select a declaration at the
  /// existing caret without a Swing caret event.
  void revealed(Tab tab) {
    publishElement(caretElement(tab), CaretSelection.REVEAL);
  }

  /// The 1-based line of the caret in the current file, or 0 when no file is open.
  int line() {
    var tab = selected.get();
    if (tab == null) return 0;
    var area = tab.editor.area();
    return area.getDocument().getDefaultRootElement().getElementIndex(area.getCaretPosition()) + 1;
  }

  /// The 1-based column of the caret in the current file, or 0 when no file is open.
  int column() {
    var tab = selected.get();
    if (tab == null) return 0;
    var area = tab.editor.area();
    var root = area.getDocument().getDefaultRootElement();
    int line = root.getElementIndex(area.getCaretPosition());
    return area.getCaretPosition() - root.getElement(line).getStartOffset() + 1;
  }

  /// The element declared at `offset` of `editor`, as the engine last listed it.
  Optional<LanguageServer.Element> elementAt(AeEditor editor, int offset) {
    var point = sourcePosition(editor.area(), offset);
    return elementAt(lsp.elements(), fileName(editor.file()), point);
  }

  private void publishPosition() {
    if (comparing.getAsBoolean()) return;
    int line = line();
    position.accept(line == 0 ? "" : "Line " + line + ", column " + column());
  }

  private Optional<LanguageServer.Element> caretElement(Tab tab) {
    if (!tab.editor.isDesignFile()) return Optional.empty();
    var area = tab.editor.area();
    var point = sourcePosition(area, area.getCaretPosition());
    // While the engine starts, the caret stays in the element the last engine listed there.
    return elementAt(lsp.shownElements(), fileName(tab.editor.file()), point);
  }

  private void publishElement(Optional<LanguageServer.Element> element, CaretSelection source) {
    // A design edit translates the source caret along with the text. That is not a navigation.
    if (!editing.replacingText())
      elementAtCaret.accept(element.map(LanguageServer.Element::name).orElse(null), source);
  }

  private static Position sourcePosition(JTextComponent area, int offset) {
    var root = area.getDocument().getDefaultRootElement();
    int line = root.getElementIndex(offset);
    return new Position(line, offset - root.getElement(line).getStartOffset());
  }

  /// Engine spans are half-open UTF-16 ranges. A line-only listing can still locate a unique
  /// declaration, but cannot decide between overlapping declarations on the same line.
  private static Optional<LanguageServer.Element> elementAt(
      List<LanguageServer.Element> elements, String file, Position point) {
    LanguageServer.Element owner = null;
    for (var element : elements) {
      if (!file.equals(element.path())
          || !element.containsPosition(point.line(), point.character())) continue;
      if (owner != null) return Optional.empty();
      owner = element;
    }
    return Optional.ofNullable(owner);
  }

  private static String breadcrumb(String file, Optional<LanguageServer.Element> element) {
    return element
        .map(e -> file + Breadcrumb.SEPARATOR + e.name() + Breadcrumb.SEPARATOR + e.kind())
        .orElse(file);
  }

  private static String fileName(Path file) {
    return file.toString().replace('\\', '/');
  }
}
