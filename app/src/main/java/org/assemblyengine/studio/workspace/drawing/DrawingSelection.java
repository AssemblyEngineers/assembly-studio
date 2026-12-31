package org.assemblyengine.studio.workspace.drawing;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.contracts.DesignFiles;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.serve.Target;
import org.assemblyengine.studio.serve.ToolClient;
import org.assemblyengine.studio.tools.DrawingShape;
import org.assemblyengine.studio.workspace.inspector.ElementInspector;
import org.assemblyengine.studio.workspace.site.ElementSelection;
import org.assemblyengine.studio.workspace.site.EngineReadiness;
import org.jspecify.annotations.Nullable;

/// The selected element as the drawing tools see it: the members the Inspector last reported, the
/// name the workspace has selected now, and whether the two still agree with the checked design.
///
/// The Inspector reports members a little after the workspace selection moves, so a member
/// selection is current only while its name is still the one selected and its snapshot is still the
/// one the language server checked. All calls belong on the EDT.
final class DrawingSelection {
  private final LanguageServer lsp;
  private ElementInspector.@Nullable MemberSelection selection;
  private Supplier<@Nullable String> selectedName =
      () -> selection == null ? null : selection.members().element().name();
  private Supplier<Workspace.Selected> selectionSnapshot = this::memberSnapshot;

  DrawingSelection(LanguageServer lsp) {
    this.lsp = lsp;
  }

  /// Takes the selected name and the selection extensions see from the workspace.
  void follow(ElementSelection workspace) {
    selectedName = workspace::current;
    selectionSnapshot = workspace.forExtension(lsp)::current;
  }

  /// Returns false when `selected` is the selection already held.
  boolean update(ElementInspector.@Nullable MemberSelection selected) {
    if (Objects.equals(selection, selected)) return false;
    selection = selected;
    return true;
  }

  /// The members the Inspector last reported, or null.
  ElementInspector.@Nullable MemberSelection current() {
    return selection;
  }

  /// The element the workspace has selected now, or null.
  @Nullable String name() {
    return selectedName.get();
  }

  /// The selection as an extension sees it.
  Workspace.Selected snapshot() {
    return selectionSnapshot.get();
  }

  /// The selected element at the snapshot its members were read from.
  Target target() {
    var held = held();
    return new Target(
        held.target().path(),
        held.target().start(),
        Optional.of(held.members().retained().snapshot()));
  }

  /// The members behind a current selection, for callers that have just checked it is current.
  private ElementInspector.MemberSelection held() {
    return Objects.requireNonNull(selection);
  }

  /// Whether the reported members belong to the element selected now and to the checked design.
  boolean isCurrent() {
    return selection != null
        && selection.members().element().name().equals(selectedName.get())
        && !lsp.checkingDesign()
        && lsp.elementsSnapshot()
            .map(selection.members().retained().snapshot()::equals)
            .orElse(true);
  }

  /// Why a tool for `kinds` cannot edit the selection, or null when it can.
  @Nullable String reason(List<String> kinds) {
    var engine = EngineReadiness.refusal(lsp.state());
    if (engine.isPresent()) return engine.get();
    if (selectedName.get() == null) return ToolBlocker.SELECT_ELEMENT.text();
    if (!isCurrent()) return "Wait for the selected element to finish loading.";
    if (held().readOnly()) return readOnlyReason("element");
    if (!kinds.contains(held().members().element().kind()))
      return "Select an element this tool can edit: " + String.join(", ", kinds) + ".";
    return null;
  }

  /// Why the host cannot edit the selected element's shape, or null when it can.
  @Nullable String shapeEditReason() {
    var engine = EngineReadiness.refusal(lsp.state());
    if (engine.isPresent()) return engine.get();
    if (selection == null) return ToolBlocker.SELECT_ELEMENT.text();
    if (selection.readOnly()) return readOnlyReason("shape");
    return isCurrent() ? null : "Wait for the selected element to finish loading.";
  }

  /// Why a read-only selection cannot be edited, naming `object`.
  String readOnlyReason(String object) {
    var held = held();
    var path = held.target().path();
    if (DesignFiles.inLibraryStore(Path.of(path.replace('\\', '/'))))
      return held.members().element().name() + " is in a locked library.";
    if (lsp.checkingDesign()) return path + " changed. Wait for the preview to update.";
    return "Fix the findings in the design before editing this " + object + ".";
  }

  /// Whether `tool` can edit the current selection's kind.
  boolean compatible(ToolClient.ToolInfo tool) {
    return isCurrent() && tool.kinds().contains(held().members().element().kind());
  }

  /// The shape a sequence tool would redraw, or empty for other tools.
  Optional<DrawingShape> shape(ToolClient.ToolInfo tool) {
    return tool.gesture().orElse(null) instanceof ToolClient.Sequence
        ? DrawingShape.read(held().members())
        : Optional.empty();
  }

  /// Whether the selected element has a shape `tool` cannot draw.
  boolean shapeMismatch(ToolClient.ToolInfo tool) {
    return shape(tool).filter(shape -> !shape.accepts(tool)).isPresent();
  }

  /// Whether the selection is still `original` under the name `name`, at the same snapshot.
  boolean same(ElementInspector.@Nullable MemberSelection original, @Nullable String name) {
    if (!Objects.equals(name, selectedName.get())) return false;
    if (original == null || selection == null) return original == selection;
    return original.target().equals(selection.target())
        && original
            .members()
            .retained()
            .snapshot()
            .equals(selection.members().retained().snapshot());
  }

  private Workspace.Selected memberSnapshot() {
    if (selection == null) return new Workspace.Selected(List.of());
    return new Workspace.Selected(
        List.of(
            new Workspace.Element(
                selection.members().element().name(),
                Optional.of(selection.target().path()),
                selection.members().solved())));
  }
}
