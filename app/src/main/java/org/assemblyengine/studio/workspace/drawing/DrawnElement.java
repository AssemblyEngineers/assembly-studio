package org.assemblyengine.studio.workspace.drawing;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.regex.Pattern;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.serve.Target;
import org.assemblyengine.studio.serve.ToolClient;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.shapes.MemberNames;
import org.jspecify.annotations.Nullable;

/// The element a drawing writes, and what the drawing reports once it ends.
///
/// A start names the element, its kind and its design file, and keeps the workspace selection from
/// before the drawing. A finished box drawn into an existing element is reported late: the report
/// waits for a members reply with a newer snapshot, and is dropped if the file's text changed in
/// the meantime. All calls belong on the EDT.
final class DrawnElement {
  private record FinishedBox(
      String file,
      @Nullable String buffer,
      WorkspaceClient.Members before,
      MemberValue.BoxValue drawn) {}

  private final LanguageServer lsp;
  private final Function<String, @Nullable String> text;
  private final DrawingSelection selection;
  private final Consumer<String> report;
  private Workspace.@Nullable Selected before;
  private @Nullable String assembly;
  private @Nullable String element, drawingFile, kind;
  private WorkspaceClient.@Nullable Members drawingMembers;
  private @Nullable FinishedBox finishedBox;
  private BiConsumer<Workspace.Element, WorkspaceEdit.Position> selectElement =
      (ignored, point) -> {};

  /// @param report shows a drawing's result to the builder
  DrawnElement(
      LanguageServer lsp,
      Function<String, @Nullable String> text,
      DrawingSelection selection,
      Consumer<String> report) {
    this.lsp = lsp;
    this.text = text;
    this.selection = selection;
    this.report = report;
  }

  void onSelectElement(BiConsumer<Workspace.Element, WorkspaceEdit.Position> select) {
    selectElement = select;
  }

  void useAssembly(String assembly) {
    this.assembly = assembly;
  }

  /// The callback that selects a finished drawing's element in the workspace.
  BiConsumer<Workspace.Element, WorkspaceEdit.Position> selectElement() {
    return selectElement;
  }

  /// A new drawing starts; a box still waiting to be reported is forgotten.
  void forgetFinishedBox() {
    finishedBox = null;
  }

  /// A tool drawing starts from the workspace selection `before`.
  void prepare(Workspace.Selected before) {
    finishedBox = null;
    this.before = before;
  }

  /// The drawing redraws the selected element `members` in `file`.
  void bind(WorkspaceClient.Members members, String file) {
    drawingMembers = members;
    kind = members.element().kind();
    drawingFile = file;
    element = members.element().name();
  }

  /// The drawing adds a new element `name` of `kind` to `file`.
  void scratch(String kind, String file, String name) {
    drawingMembers = null;
    this.kind = kind;
    drawingFile = file;
    element = name;
  }

  Workspace.@Nullable Selected before() {
    return before;
  }

  boolean isScratch() {
    return drawingMembers == null;
  }

  /// The design file the drawing writes, or null before any tool drawing started.
  @Nullable String file() {
    return drawingFile;
  }

  /// Where the worker's edit goes now, or null when the element is no longer where the draft left
  /// it.
  @Nullable Target target(Target original) {
    if (element == null) return Target.of(original.path(), original.start());
    var key = lsp.retainedTarget(workspaceName(element)).orElse(null);
    if (key != null) {
      // A draft keeps its original element and file. Coordinates belong to the new binding.
      return key.path().equals(original.path())
          ? Target.of(key.path(), new WorkspaceEdit.Position(key.line(), key.character()))
              .at(key.snapshot())
          : null;
    }
    if (lsp.checkingDesign() || lsp.elementsSnapshot().isPresent()) return null;
    // Demo and recorded sessions may have source text without a language-server binding.
    return Target.of(original.path(), elementStart(original));
  }

  private WorkspaceEdit.Position elementStart(Target fallback) {
    String source = text.apply(fallback.path());
    if (source == null || element == null || kind == null) return fallback.start();
    var block =
        Pattern.compile(
                "(?m)^([ \t]*)"
                    + Pattern.quote(kind)
                    + "[ \t]+"
                    + Pattern.quote(localName(element))
                    + "[ \t]*\\{")
            .matcher(source);
    // If the named target was removed, EOF lets the worker refuse it instead of accidentally
    // drawing into a different block at the old position.
    int offset = block.find() ? block.end(1) : source.length();
    long line = 0;
    int start = 0;
    for (int i = 0; i < offset; i++)
      if (source.charAt(i) == '\n') {
        line++;
        start = i + 1;
      }
    return new WorkspaceEdit.Position(line, offset - start);
  }

  /// Reports the drawn element, selects it, and returns the workspace selection after it.
  Workspace.Selected after(
      List<Point> points, @Nullable String buffer, ToolClient.@Nullable Placement placement) {
    // Both starts name the element and the file together, and only a started drawing finishes.
    String element = Objects.requireNonNull(this.element);
    String drawingFile = Objects.requireNonNull(this.drawingFile);
    if (drawingMembers == null) report.accept(element + " added.");
    // A tool finished by its pick has no drawn box to look for.
    else if (placement instanceof ToolClient.Box && !points.isEmpty())
      finishedBox =
          new FinishedBox(
              drawingFile,
              buffer,
              drawingMembers,
              new MemberValue.BoxValue(new Span(points.getFirst(), points.getLast())));
    else report.accept(element + " updated.");
    var selected = new Workspace.Element(workspaceName(element), Optional.of(drawingFile));
    selectElement.accept(
        selected, elementStart(Target.of(drawingFile, new WorkspaceEdit.Position(0, 0))));
    return new Workspace.Selected(List.of(selected));
  }

  // Scratch starts use a declaration name. Bound members already carry the workspace identity.
  private String workspaceName(String name) {
    return assembly != null && drawingMembers == null ? assembly + "." + name : name;
  }

  private String localName(String name) {
    if (assembly == null || !name.startsWith(assembly + ".")) return name;
    return name.substring(assembly.length() + 1);
  }

  /// Reports a finished box once the selection's members include it.
  void selectionChanged() {
    var selected = selection.current();
    if (finishedBox == null || selected == null || selected.readOnly()) return;
    var finished = finishedBox;
    String buffer = finished.buffer();
    if (buffer == null || !buffer.equals(text.apply(finished.file()))) {
      finishedBox = null;
      return;
    }
    var after = selected.members();
    if (!finished.file().equals(selected.target().path())
        || !finished.before().element().name().equals(after.element().name())
        || finished.before().retained().snapshot().equals(after.retained().snapshot())) return;
    finishedBox = null;
    var added = addedBoxName(finished.before(), after, finished.drawn());
    report.accept(added == null ? after.element().name() + " updated." : added + " added.");
  }

  private static @Nullable String addedBoxName(
      WorkspaceClient.Members before, WorkspaceClient.Members after, MemberValue.BoxValue drawn) {
    String added = null;
    for (var member : after.members()) {
      if (member.type() != MemberType.RECORDS) continue;
      var next = rows(member);
      if (next.isEmpty() || !next.getLast().containsValue(drawn)) continue;
      var earlier =
          before.members().stream()
              .filter(previous -> previous.name().equals(member.name()))
              .findFirst()
              .orElse(null);
      var old = earlier == null ? List.of() : rows(earlier);
      if (next.size() != old.size() + 1 || !next.subList(0, old.size()).equals(old)) continue;
      if (added != null) return null;
      added = MemberNames.address(after, new ShapeId(member.name(), old.size(), null));
    }
    return added;
  }

  private static List<Map<String, MemberValue>> rows(Member member) {
    return member.written().map(Member.Written::value).orElse(null)
            instanceof MemberValue.RecordsValue value
        ? value.rows()
        : List.of();
  }

  /// The first `kind_N` name that no element and no word in `source` uses.
  String uniqueName(String kind, String source) {
    String prefix = (kind.equals("water_body") ? "water" : kind) + "_";
    var names = new HashSet<String>();
    for (var value : lsp.elements()) names.add(localName(value.name()));
    var words = Pattern.compile("\\b" + Pattern.quote(prefix) + "[0-9]+\\b").matcher(source);
    while (words.find()) names.add(words.group());
    int i = 1;
    while (names.contains(prefix + i)) i++;
    return prefix + i;
  }
}
