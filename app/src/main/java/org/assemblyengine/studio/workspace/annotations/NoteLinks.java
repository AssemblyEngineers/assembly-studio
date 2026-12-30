package org.assemblyengine.studio.workspace.annotations;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.proposal.Annotation;
import org.assemblyengine.studio.proposal.Annotations;
import org.jspecify.annotations.Nullable;

/// Judges each note's link against the settled design, remembering on the event thread which
/// declaration each linked note was last seen on.
///
/// Two pieces of evidence can show that a same-named element is another one: the kind recorded with
/// the note, which survives a restart, and a change of kind or design file since Studio last saw
/// the note linked in this session. Neither covers a replacement with the same name, kind and file
/// between two settled checks, which no data the engine reports can reveal.
final class NoteLinks {
  static final String REPLACED = "Studio saw it give way to another element of the same name.";
  private final Map<String, LanguageServer.Element> seen = new HashMap<>();
  private final List<Rename> renames = new ArrayList<>();

  /// A rename whose design, notes and check have not all caught up with each other. A rename saves
  /// the design before it moves the notes, and the engine checks the design in its own time, so a
  /// note can be on one name while the settled design still has, or already has, the other.
  static final class Rename {
    private final String file;
    private final String from;
    private final String to;
    private @Nullable String result;

    Rename(String file, String from, String to) {
      this.file = file;
      this.from = from;
      this.to = to;
    }

    /// The files are written and the notes read again since.
    void ended(boolean renamed) {
      result = renamed ? to : from;
    }

    private boolean over(List<LanguageServer.Element> settled) {
      return result != null && declared(settled, result);
    }

    private boolean explains(Annotation note, List<LanguageServer.Element> settled) {
      var name = note.element().orElseThrow();
      if (!Annotations.matchesDeclaration(note, name, file) || declared(settled, name))
        return false;
      return name.equals(from) && declared(settled, to)
          || name.equals(to) && declared(settled, from);
    }

    private boolean declared(List<LanguageServer.Element> settled, String name) {
      return settled.stream()
          .anyMatch(element -> element.name().equals(name) && element.path().equals(file));
    }
  }

  private boolean betweenNames(Annotation note, Optional<List<LanguageServer.Element>> settled) {
    return settled
        .filter(elements -> renames.stream().anyMatch(rename -> rename.explains(note, elements)))
        .isPresent();
  }

  void renaming(Rename rename) {
    renames.add(rename);
  }

  /// Forgets the renames that the settled design shows the result of, after which a missing element
  /// is missing again.
  void settle(Optional<List<LanguageServer.Element>> settled) {
    settled.ifPresent(elements -> renames.removeIf(rename -> rename.over(elements)));
  }

  /// @param settled the elements of the settled design, or empty while the engine is checking
  NoteLink judge(
      Annotation note, Annotations.Link recorded, Optional<List<LanguageServer.Element>> settled) {
    if (note.element().isEmpty()) return new NoteLink.General();
    if (note.lostAssociation()) return new NoteLink.Missing();
    if (betweenNames(note, settled)) return new NoteLink.Unsettled();
    var match =
        settled.map(elements ->
            elements.stream()
                .filter(
                    element -> Annotations.matchesDeclaration(note, element.name(), element.path()))
                .findFirst());
    if (match.isPresent() && match.get().isEmpty()) {
      seen.remove(note.id());
      return new NoteLink.Missing();
    }
    var current = match.flatMap(found -> found).orElse(null);
    var previous = seen.get(note.id());
    var kind = recorded.kind().or(() -> Optional.ofNullable(previous).map(e -> e.kind()));
    if (current != null && kind.isPresent() && !kind.get().equals(current.kind()))
      return new NoteLink.Uncertain(
          "It is "
              + article(current.kind())
              + " now, and the note was made on "
              + article(kind.get())
              + " element.");
    if (current != null
        && previous != null
        && note.file().isEmpty()
        && !previous.path().equals(current.path()))
      return new NoteLink.Uncertain(
          "It is in "
              + current.path()
              + " now, and the note was made on the one in "
              + previous.path()
              + ".");
    if (recorded.uncertain()) return new NoteLink.Uncertain(REPLACED);
    if (current == null) return new NoteLink.Unsettled();
    seen.put(note.id(), current);
    return new NoteLink.Linked(current);
  }

  /// Forgets notes that are no longer in the file.
  void retain(Collection<String> ids) {
    seen.keySet().retainAll(ids);
  }

  /// Forgets what a relinked note was seen on, so its new element is judged afresh.
  void relinked(String id) {
    seen.remove(id);
  }

  private static String article(String kind) {
    return ("aeiou".indexOf(Character.toLowerCase(kind.charAt(0))) >= 0 ? "an " : "a ") + kind;
  }
}
