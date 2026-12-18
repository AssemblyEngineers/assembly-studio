package org.assemblyengine.studio.workspace.annotations;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.proposal.Annotation;
import org.assemblyengine.studio.proposal.Annotations;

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

  /// @param settled the elements of the settled design, or empty while the engine is checking
  NoteLink judge(
      Annotation note, Annotations.Link recorded, Optional<List<LanguageServer.Element>> settled) {
    if (note.element().isEmpty()) return new NoteLink.General();
    if (note.lostAssociation()) return new NoteLink.Missing();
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
