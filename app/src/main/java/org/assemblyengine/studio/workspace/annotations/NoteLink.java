package org.assemblyengine.studio.workspace.annotations;

import org.assemblyengine.studio.lsp.LanguageServer;

/// What Studio can say about the element a note was made on, by the design the engine last settled.
///
/// The engine names declarations but gives them no identity that lasts from one check to the next.
/// A note therefore follows its element by name and design file, and by the element's kind where
/// Studio recorded it. An element deleted and recreated with the same name, kind and file between
/// two settled checks leaves no trace in that data, so it reads as [Linked]. See [NoteLinks].
sealed interface NoteLink {
  /// The note names no element.
  record General() implements NoteLink {}

  /// The engine is still checking the design, so the link is neither confirmed nor doubted yet.
  record Unsettled() implements NoteLink {}

  /// The settled design has the note's element, and nothing suggests it is another one.
  record Linked(LanguageServer.Element element) implements NoteLink {}

  /// The settled design has no element of the note's name in its design file.
  record Missing() implements NoteLink {}

  /// An element of the note's name is there, but it may not be the one the note was made on.
  ///
  /// @param reason a sentence that says what makes the link doubtful
  record Uncertain(String reason) implements NoteLink {}
}
