package org.assemblyengine.studio.workspace;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic;
import org.assemblyengine.studio.serve.WorkspaceEdit;

/// The edit that moves one block of a design file's text to the end of another file, as it is
/// written. `site.ae` holds only the site block, and the engine's step for any other block there is
/// to move it to a design file: this is that move, done for the builder.
final class BlockMove {
  private BlockMove() {}

  // The engine's words for the finding name the block's type: "a `cells` block cannot be here".
  private static final Pattern TYPE = Pattern.compile("a `([A-Za-z_][A-Za-z0-9_]*)` block");

  /// The version attached to the finding when its action was chosen. A later check may concern
  /// another file, so the source version must still match even if the finding looks the same.
  record Finding(Diagnostic diagnostic, long connection, Integer version, boolean checking) {
    static Finding seen(Diagnostic diagnostic, LanguageServer lsp) {
      return new Finding(
          diagnostic,
          lsp.connectionGeneration(),
          lsp.fileVersions().get(diagnostic.file()),
          lsp.checkingDesign());
    }

    Path file() {
      return Path.of(diagnostic.file());
    }

    boolean stale(LanguageServer lsp) {
      return checking
          || connection != lsp.connectionGeneration()
          || !Objects.equals(version, lsp.fileVersions().get(diagnostic.file()));
    }
  }

  enum DestinationKind {
    EXISTING,
    NEW
  }

  record Destination(Path file, DestinationKind kind) {
    boolean createsFile() {
      return kind == DestinationKind.NEW;
    }
  }

  sealed interface Outcome {
    record Declined(String message) implements Outcome {}

    record MovedNotSaved(String message) implements Outcome {}

    record Saved() implements Outcome {}
  }

  /// Where a block is in its file's text.
  ///
  /// @param start the offset of the first line of the block, or of the comments just above it
  /// @param end the offset after the line that closes it, and after one blank line that would
  ///   otherwise be left doubled
  /// @param text the block as it is to be written to the other file, ending in a line break
  record Block(int start, int end, String text) {}

  /// A file's text as the move found it.
  ///
  /// @param uri its `file:` URI
  /// @param version the version of its open buffer, or null when it is not open; the text is then
  ///   the saved file's, and the edit replaces that text only if the file still holds it
  /// @param absent whether the file is not there yet, so the edit makes it, and only if no file has
  ///   taken its name meanwhile. Making it in the same edit as the move means it exists only once
  ///   the block is in it, and Undo takes it away with the move.
  record Source(String uri, Long version, String text, boolean absent) {
    Source(String uri, Long version, String text) {
      this(uri, version, text, false);
    }
  }

  /// The type of block a finding is about, from the engine's words, or null.
  static String blockType(Diagnostic finding) {
    var found = TYPE.matcher(finding.message());
    return found.find() ? found.group(1) : null;
  }

  /// Why a finding's block cannot be moved now, or null when it can.
  ///
  /// A finding from an earlier check names a line of earlier text, and moving what is on that line
  /// now could move the wrong block. So the finding must still be one the engine reports, with no
  /// check in flight, and its line must still start with the type of block it is about.
  ///
  /// @param stale whether the finding may be of other text: a check was in flight when the builder
  ///   saw it, or its file has changed since
  /// @param current the findings the engine reports now
  /// @param text the finding's file as the move would edit it
  static String refusal(boolean stale, List<Diagnostic> current, Diagnostic finding, String text) {
    if (stale || !current.contains(finding))
      return "The finding changed before the move. Wait for the check to finish, then try again.";
    var type = blockType(finding);
    if (type == null) return "Studio couldn't tell which block the finding is about.";
    if (at(text, finding.line(), type) == null)
      return "Studio couldn't find where the " + type + " block on that line ends.";
    return null;
  }

  /// The line ending the text already uses, so a moved block does not mix two in one file.
  static String lineEnding(String text) {
    return text.contains("\r\n") ? "\r\n" : "\n";
  }

  /// The block of `type` that starts on a line, with the comment lines just above it, or null when
  /// the line starts with something else or its braces do not close.
  ///
  /// @param line the 0-based line the engine's finding gives for the block
  static Block at(String text, int line, String type) {
    var lines = text.split("\n", -1);
    if (line < 0 || line >= lines.length) return null;
    // `site s {} cells p {` has a block of the finding's type on its line, but not first: moving
    // from the line's start would take the site block too.
    if (!lines[line].matches("\\s*" + Pattern.quote(type) + "(\\s.*|\\{.*|)\\r?")) return null;
    int last = closingLine(lines, line);
    if (last < 0) return null;
    int first = line;
    // Comments written just above the block are about it, so they go with it.
    while (first > 0 && lines[first - 1].strip().startsWith("#")) first--;
    int start = offset(lines, first);
    int end = Math.min(text.length(), offset(lines, last + 1));
    var block = text.substring(start, end);
    if (!block.endsWith("\n")) block += lineEnding(text);
    // The blank line after the block goes too when one is left before it, so none is doubled.
    boolean blankBefore = first == 0 || lines[first - 1].isBlank();
    if (blankBefore && last + 1 < lines.length - 1 && lines[last + 1].isBlank())
      end = offset(lines, last + 2);
    // A block last in its file takes the blank lines before it along, so the file does not end in
    // the gap that set the block apart.
    if (text.substring(end).isBlank()) {
      int kept = first;
      while (kept > 0 && lines[kept - 1].isBlank()) kept--;
      start = offset(lines, kept);
      end = text.length();
    }
    return new Block(start, end, block);
  }

  /// The edit that takes the block out of one file and adds it at the end of the other, in the line
  /// ending the other file uses.
  static WorkspaceEdit edit(Source from, Block block, Source to) {
    String ending = to.text().contains("\n") ? lineEnding(to.text()) : lineEnding(from.text());
    String moved = block.text().replace("\r\n", "\n").replace("\n", ending);
    String gap =
        to.text().isBlank()
            ? ""
            : to.text().endsWith(ending + ending)
                ? ""
                : to.text().endsWith(ending) ? ending : ending + ending;
    var removed =
        new WorkspaceEdit.TextEdit(
            new WorkspaceEdit.Range(
                position(from.text(), block.start()), position(from.text(), block.end())),
            "");
    var end = position(to.text(), to.text().length());
    var added = new WorkspaceEdit.TextEdit(new WorkspaceEdit.Range(end, end), gap + moved);
    return new WorkspaceEdit(
        List.of(
            change(
                from,
                removed,
                from.text().substring(0, block.start()) + from.text().substring(block.end())),
            change(to, added, to.text() + gap + moved)));
  }

  /// An open file takes the text edit at its buffer's version. A file that is not open is replaced
  /// whole, and only if it still holds the text the edit was made from.
  private static WorkspaceEdit.Change change(
      Source file, WorkspaceEdit.TextEdit edit, String after) {
    if (file.absent()) return new WorkspaceEdit.LocalFile(file.uri(), null, null, null, after);
    return file.version() != null
        ? new WorkspaceEdit.FileEdit(file.uri(), file.version(), List.of(edit))
        : new WorkspaceEdit.LocalFile(file.uri(), null, file.text(), file.text(), after);
  }

  /// The line whose `}` closes the first `{` from `line` on, or -1. Braces in strings and after a
  /// `#` comment are not counted.
  private static int closingLine(String[] lines, int line) {
    int depth = 0;
    boolean opened = false;
    for (int i = line; i < lines.length; i++) {
      boolean quoted = false;
      var text = lines[i];
      for (int c = 0; c < text.length(); c++) {
        char ch = text.charAt(c);
        if (quoted) {
          if (ch == '\\') c++;
          else if (ch == '"') quoted = false;
        } else if (ch == '"') quoted = true;
        else if (ch == '#') break;
        else if (ch == '{') {
          depth++;
          opened = true;
        } else if (ch == '}') {
          if (--depth < 0) return -1;
          if (opened && depth == 0) return i;
        }
      }
    }
    return -1;
  }

  private static int offset(String[] lines, int line) {
    int offset = 0;
    for (int i = 0; i < line && i < lines.length; i++) offset += lines[i].length() + 1;
    return offset;
  }

  private static WorkspaceEdit.Position position(String text, int offset) {
    int line = 0, lineStart = 0;
    for (int i = 0; i < offset; i++)
      if (text.charAt(i) == '\n') {
        line++;
        lineStart = i + 1;
      }
    return new WorkspaceEdit.Position(line, offset - lineStart);
  }
}
