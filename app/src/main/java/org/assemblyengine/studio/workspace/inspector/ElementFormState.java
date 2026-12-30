package org.assemblyengine.studio.workspace.inspector;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import org.assemblyengine.studio.forms.MemberPresentation.Provider;
import org.assemblyengine.studio.lsp.LanguageServer.Element;
import org.assemblyengine.studio.serve.WorkspaceClient.ElementRef;
import org.assemblyengine.studio.serve.WorkspaceClient.ElementTarget;
import org.assemblyengine.studio.serve.WorkspaceClient.Members;
import org.assemblyengine.studio.serve.WorkspaceEdit.Position;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.workspace.inspector.ElementInspector.MemberSelection;
import org.jspecify.annotations.Nullable;

/// Owns the Inspector's element form on the event thread. A selection and its resolved declaration
/// identify a session. A read can supersede an earlier read, and controls can keep their state
/// across compatible replies. Both are valid only in the session they came from.
final class ElementFormState {
  record Declaration(ElementRef element, ElementTarget target, long connection) {
    static Declaration of(Element element, long connection) {
      return new Declaration(
          new ElementRef(element.name(), element.kind(), element.component()),
          new ElementTarget(
              element.path(), new Position(element.first(), element.firstCharacter())),
          connection);
    }
  }

  record Read(Declaration declaration, EditSource source) {
    boolean matches(Members reply) {
      // Demo listings can omit the snapshot. Their recorded request still specifies the exact
      // path and start, and the reply must identify the same element as the listing.
      return declaration.element().equals(reply.element())
          && source.snapshot().map(reply.retained().snapshot()::equals).orElse(true);
    }
  }

  record Resolution(@Nullable Element element, boolean ambiguous) {}

  /// A drawing may finish its print across equivalent observations of the same settings. A
  /// withdrawal ends that binding even if a retry later returns those same settings.
  static final class Publication {
    private final EditSource source;
    private MemberSelection members;

    private Publication(EditSource source, MemberSelection members) {
      this.source = source;
      this.members = members;
    }

    EditSource source() {
      return source;
    }

    MemberSelection members() {
      return members;
    }

    private boolean sameInput(EditSource nextSource, MemberSelection next) {
      return source.equals(nextSource)
          && members.readOnly() == next.readOnly()
          && sameControls(members, next)
          && sameValues(members.members(), next.members());
    }
  }

  private record ReadBeforeWrite(Read read, Binding input) {}

  // javac drops a qualified annotation from a compact constructor's parameter, and an incremental
  // compile then reads override as non-null. So Provider is imported and written plain.
  record Binding(
      MemberSelection selected,
      EditSource source,
      @Nullable String readOnly,
      List<String> elements,
      @Nullable Provider override) {
    Binding {
      elements = List.copyOf(elements);
    }

    private boolean sameControls(Binding next) {
      return Objects.equals(readOnly, next.readOnly)
          && elements.equals(next.elements)
          && override == next.override
          && ElementFormState.sameControls(selected, next.selected);
    }

    private boolean sameSettings(Binding next) {
      return sameControls(next) && sameValues(selected.members(), next.selected.members());
    }
  }

  private static boolean sameControls(MemberSelection before, MemberSelection after) {
    return before.target().equals(after.target())
        && Objects.equals(before.prints(), after.prints())
        && before.members().element().equals(after.members().element())
        && before.members().presentation().equals(after.members().presentation())
        && before.members().groups().equals(after.members().groups());
  }

  private static boolean sameValues(Members before, Members after) {
    return before.retained().snapshot().equals(after.retained().snapshot())
        && before.retained().versions().equals(after.retained().versions())
        && before.members().equals(after.members());
  }

  /// A form's submit callback captures this identity. Rebinding changes its data without giving a
  /// retired control either the new binding or the right to submit.
  static final class Form {
    private final Declaration declaration;
    private Binding binding;
    private final SeenValues seen = new SeenValues();

    private Form(Declaration declaration, Binding binding) {
      this.declaration = declaration;
      this.binding = binding;
    }

    String kind() {
      return declaration.element().kind();
    }

    /// The component that declares the element's kind, and so its settings.
    String component() {
      return declaration.element().component();
    }

    /// The design file that declares the element, relative to the site.
    String path() {
      return declaration.target().path();
    }

    Binding binding() {
      return binding;
    }

    /// What the person sees each setting of this form hold.
    SeenValues seen() {
      return seen;
    }
  }

  enum FormChange {
    KEEP,
    REPLACE,
    RESTORE
  }

  private @Nullable String selectedName;
  private @Nullable Path selectedFile;
  private long session;
  private @Nullable Declaration declaration;
  private @Nullable Read read;
  private @Nullable Publication publication;
  private @Nullable Form form;
  private boolean retired;
  private @Nullable Binding draft;
  private @Nullable ReadBeforeWrite accepted;
  private @Nullable ShapeId pendingShape;
  private @Nullable ShapeId pendingSetting;

  boolean select(@Nullable String name, @Nullable Path file) {
    if (Objects.equals(selectedName, name) && Objects.equals(selectedFile, file)) return false;
    selectedName = name;
    selectedFile = file;
    declaration = null;
    reset();
    return true;
  }

  Resolution resolve(List<Element> elements) {
    return resolve(elements, selectedName, selectedFile);
  }

  /// The one element called `name`, in `selectedFile` when that is known.
  static Resolution resolve(
      List<Element> elements, @Nullable String name, @Nullable Path selectedFile) {
    var file = selectedFile == null ? null : selectedFile.toString().replace('\\', '/');
    var matches =
        elements.stream()
            .filter(element -> element.name().equals(name))
            .filter(element -> file == null || file.equals(element.path()))
            .limit(2)
            .toList();
    return new Resolution(matches.size() == 1 ? matches.getFirst() : null, matches.size() > 1);
  }

  /// A temporarily missing declaration can return with its state intact. A different position,
  /// kind, file or connection cannot inherit either pending addresses or controls.
  boolean follow(Declaration next) {
    boolean changed = declaration != null && !declaration.equals(next);
    if (changed) reset();
    declaration = next;
    return changed;
  }

  private void reset() {
    session++;
    invalidateRead();
    form = null;
    retired = false;
    draft = null;
    pendingShape = null;
    pendingSetting = null;
  }

  long session() {
    return session;
  }

  boolean owns(EditSource source) {
    return source.selection() == session;
  }

  boolean refersTo(Declaration current) {
    return Objects.equals(declaration, current);
  }

  void invalidateRead() {
    read = null;
    accepted = null;
  }

  Read beginRead(EditSource source) {
    accepted = null;
    // A read starts only once the element is followed, and a new selection drops earlier reads.
    read = new Read(Objects.requireNonNull(declaration), source);
    return read;
  }

  boolean owns(Read candidate) {
    return read == candidate;
  }

  @Nullable Publication publication() {
    // The host still needs a withdrawal notification when a session ends.
    return publication != null && owns(publication.source()) ? publication : null;
  }

  void publish(Read from, MemberSelection selected) {
    if (publication != null && publication.sameInput(from.source(), selected))
      publication.members = selected;
    else publication = new Publication(from.source(), selected);
  }

  boolean withdraw() {
    if (publication == null) return false;
    publication = null;
    return true;
  }

  boolean ownsInput(Publication input) {
    return publication() == input;
  }

  @Nullable Form form() {
    return retired ? null : form;
  }

  boolean owns(Form candidate) {
    return candidate == form();
  }

  boolean ownsInput(Form owner, Binding submitted) {
    return owns(owner)
        && (owner.binding == submitted
            || owner.binding.source().equals(submitted.source())
                && owner.binding.sameSettings(submitted));
  }

  void retireForm() {
    retired = true;
    draft = null;
    accepted = null;
  }

  void retainDraft(Form owner) {
    if (owns(owner)) draft = owner.binding;
  }

  void accepted(Form owner, Binding submitted) {
    if (!owns(owner)) return;
    draft = null;
    accepted =
        read != null && ownsInput(owner, submitted) ? new ReadBeforeWrite(read, submitted) : null;
  }

  /// The writer can finish before the engine publishes its new text. An editable echo of the input
  /// publication from an earlier read would restore the old values over the accepted input. A later
  /// read is free to report changes such as an undo.
  boolean repeatsAcceptedInput(Read from, Binding next, boolean displays) {
    if (accepted == null || accepted.read() != from || displays || next.readOnly() != null)
      return false;
    var input = accepted.input();
    return input.source().equals(next.source())
        && input.selected().members().retained().compile()
            == next.selected().members().retained().compile()
        && input.sameSettings(next);
  }

  FormChange install(Binding next, boolean displays) {
    accepted = null;
    if (canKeep(next, displays)) {
      var kept = Objects.requireNonNull(form);
      kept.binding = next;
      kept.seen.clear();
      return FormChange.KEEP;
    }
    var change = form == null ? FormChange.REPLACE : FormChange.RESTORE;
    form = new Form(Objects.requireNonNull(declaration), next);
    retired = false;
    draft = null;
    return change;
  }

  private boolean canKeep(Binding next, boolean displays) {
    var current = form();
    if (current == null || pendingSetting != null) return false;
    var previous = current.binding;
    if (previous.readOnly() != null) return false;
    return displays && previous.sameControls(next)
        || draft != null && draft.source().equals(next.source()) && draft.sameSettings(next);
  }

  @Nullable ShapeId pendingShape() {
    return pendingShape;
  }

  void pendingShape(@Nullable ShapeId address) {
    pendingShape = address;
  }

  @Nullable ShapeId pendingSetting() {
    return pendingSetting;
  }

  void pendingSetting(@Nullable ShapeId address) {
    pendingSetting = address;
  }
}
