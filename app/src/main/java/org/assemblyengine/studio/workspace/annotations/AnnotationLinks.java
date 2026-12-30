package org.assemblyengine.studio.workspace.annotations;

import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.proposal.Annotation;
import org.assemblyengine.studio.proposal.Annotations;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.assemblyengine.studio.shapes.MemberNames;
import org.assemblyengine.studio.workspace.inspector.ElementInspector;
import org.assemblyengine.studio.workspace.site.ElementSelection;
import org.jspecify.annotations.Nullable;

/// Decides what a new spatial note is placed on: the selected element, its design file, its kind as
/// evidence of which element it was, and the part the Inspector shows when the Inspector's reply is
/// for that same element in that same file.
public final class AnnotationLinks {
  private final ElementSelection selection;
  private final LanguageServer lsp;
  private final Supplier<ElementInspector.@Nullable MemberSelection> members;
  private final Supplier<ElementShapes.@Nullable ShapeId> address;

  /// @param members the Inspector's current reply, or its form's while a check has withdrawn it
  /// @param address the part the Inspector shows, or null
  public AnnotationLinks(
      ElementSelection selection,
      LanguageServer lsp,
      Supplier<ElementInspector.@Nullable MemberSelection> members,
      Supplier<ElementShapes.@Nullable ShapeId> address) {
    this.selection = selection;
    this.lsp = lsp;
    this.members = members;
    this.address = address;
  }

  /// Gives the panel its targets and the design it checks notes against.
  public void connect(AnnotationsPanel annotations, ElementShapes shapes) {
    annotations.selection(this::target);
    annotations.settledDesign(
        () -> lsp.designCurrent() ? Optional.of(lsp.elements()) : Optional.empty());
    annotations.addressedShape(part ->
        shapes.current().filter(part::equals).isPresent()
            ? shapes.currentShape()
            : Optional.empty());
  }

  Optional<Annotations.Target> target() {
    var element = selection.current();
    if (element == null) return Optional.empty();
    var file =
        Optional.ofNullable(selection.file())
            .map(path -> path.toString().replace(path.getFileSystem().getSeparator(), "/"))
            .or(() ->
                lsp.elements().stream()
                    .filter(candidate -> candidate.name().equals(element))
                    .findFirst()
                    .map(LanguageServer.Element::path));
    // The kind is evidence of which element this is, if a same-named one later takes its place.
    var kind =
        (lsp.designCurrent() ? lsp.elements() : List.<LanguageServer.Element>of())
            .stream()
                .filter(candidate ->
                    candidate.name().equals(element)
                        && file.map(candidate.path()::equals).orElse(true))
                .findFirst()
                .map(LanguageServer.Element::kind);
    var selected = members.get();
    // A retained reply can still identify the selected declaration while source is incomplete.
    // A matching name alone cannot carry an address over to a different design file.
    if (selected == null || !selected.members().element().name().equals(element))
      return Optional.of(new Annotations.Target(element, file, Optional.empty(), kind));
    var retainedFile = selected.target().path();
    if (file.isPresent() && !file.get().equals(retainedFile))
      return Optional.of(new Annotations.Target(element, file, Optional.empty(), kind));
    var shown = selected.members();
    var part =
        Optional.ofNullable(address.get())
            .map(id -> new Annotation.MemberAddress(id, MemberNames.address(shown, id)));
    return Optional.of(new Annotations.Target(element, Optional.of(retainedFile), part, kind));
  }
}
