package org.assemblyengine.studio.workspace.editor;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.jspecify.annotations.Nullable;

/// The edit that moves one block of a design file's text to the end of another file, as it is
/// written. A header holds its own declaration. This move puts the rejected block in a design file.
public final class BlockMove {
  private BlockMove() {}

  // The engine's words for the finding name the block's type: "a `cells` block cannot be here".
  private static final Pattern TYPE = Pattern.compile("a `([A-Za-z_][A-Za-z0-9_]*)` block");

  /// The version attached to the finding when its action was chosen. A later check may concern
  /// another file, so the source version must still match even if the finding looks the same.
  public record Finding(
      Diagnostic diagnostic, long connection, @Nullable Integer version, boolean checking) {
    public static Finding seen(Diagnostic diagnostic, LanguageServer lsp) {
      return new Finding(
          diagnostic,
          lsp.connectionGeneration(),
          lsp.fileVersions().get(diagnostic.file()),
          lsp.checkingDesign());
    }

    public Path file() {
      return Path.of(diagnostic.file());
    }

    boolean stale(LanguageServer lsp) {
      return checking
          || connection != lsp.connectionGeneration()
          || !Objects.equals(version, lsp.fileVersions().get(diagnostic.file()));
    }
  }

  /// Whether a block moves into a design file that exists or into one the move creates.
  public enum DestinationKind {
    EXISTING,
    NEW
  }

  /// The design file a block moves into.
  public record Destination(Path file, DestinationKind kind) {
    public boolean createsFile() {
      return kind == DestinationKind.NEW;
    }
  }

  /// How a block move ended: declined before any change, moved without saving both files, or saved.
  public sealed interface Outcome {
    record Declined(String message) implements Outcome {}

    record MovedNotSaved(String message) implements Outcome {}

    record Saved() implements Outcome {}
  }

  /// Why one of a move's two saves did not finish.
  public sealed interface SaveStop {
    record ChangedOnDisk() implements SaveStop {}

    record TabChanged() implements SaveStop {}

    record NotStarted() implements SaveStop {}

    /// @param reason the error's words, or null when it gave none
    record Failed(@Nullable String reason) implements SaveStop {}

    /// The destination on disk lost the block between its save and the source's.
    record DestinationLost() implements SaveStop {}
  }

  /// What a move that stopped partway left in each file, in words for the builder. The destination
  /// is saved first, so a stop before its save leaves the block only in the source on disk, and a
  /// stop after it leaves the block in the destination, and in the source too unless its save
  /// finished. Each message names the safe next step, which a later move can always be: a move into
  /// a file that already holds the block only takes it out of the source.
  public record Partial(Path from, Path to) {
    String destinationNotSaved(SaveStop stop) {
      String source = SitePath.slashed(from), destination = SitePath.slashed(to);
      String why =
          switch (stop) {
            case SaveStop.ChangedOnDisk _ ->
                "Studio couldn’t save " + destination + " because it changed on disk";
            case SaveStop.TabChanged _ ->
                "Studio didn’t save " + destination + " because its tab changed";
            case SaveStop.Failed failed -> "Studio couldn’t save " + destination + cause(failed);
            case SaveStop.NotStarted _, SaveStop.DestinationLost _ ->
                "Studio couldn’t save " + destination + " yet";
          };
      String next =
          switch (stop) {
            case SaveStop.ChangedOnDisk _ ->
                "Compare " + destination + " with the disk version and save it";
            case SaveStop.TabChanged _ -> "Review " + destination + " and save it";
            default -> "Save " + destination;
          };
      return "The block is still in "
          + source
          + ". "
          + why
          + ", so the copy of the block is only in its tab. "
          + next
          + ", then move the block again.";
    }

    String destinationLost() {
      return SitePath.slashed(to)
          + " changed on disk after Studio saved the block there, and it no longer has the block."
          + " Studio left "
          + SitePath.slashed(from)
          + " as it was, so the block is still there.";
    }

    /// The source refused the removal, whether it changed, could not be written or never started.
    String sourceKept() {
      String source = SitePath.slashed(from);
      return SitePath.slashed(to)
          + " now has the block, but Studio couldn’t take it out of "
          + source
          + " and left that file as it is. Check "
          + source
          + ": if it still has the block, move the block again to take it out.";
    }

    public String sourceNotSaved(SaveStop stop) {
      String source = SitePath.slashed(from), destination = SitePath.slashed(to);
      String withoutBlock = " Its tab shows " + source + " without the block.";
      String stillThere = ", so " + source + " on disk still has its copy.";
      return switch (stop) {
        case SaveStop.ChangedOnDisk _ ->
            destination
                + " now has the block. Studio couldn’t save "
                + source
                + " because it changed on disk, so "
                + source
                + " on disk is as the other program left it."
                + withoutBlock
                + " Compare "
                + source
                + " with the disk version before you save it.";
        case SaveStop.Failed failed ->
            destination
                + " now has the block. Studio couldn’t save "
                + source
                + cause(failed)
                + stillThere
                + withoutBlock
                + " Save "
                + source
                + " to finish the move.";
        case SaveStop.NotStarted _ ->
            destination
                + " now has the block. Studio couldn’t save "
                + source
                + " yet"
                + stillThere
                + withoutBlock
                + " Save "
                + source
                + " to finish the move.";
        case SaveStop.TabChanged _ ->
            destination
                + " now has the block. Studio didn’t save "
                + source
                + " because its tab changed"
                + stillThere
                + " Review "
                + source
                + " and save it to finish the move.";
        case SaveStop.DestinationLost _ ->
            destination
                + " changed on disk after Studio saved the block there, and it no longer has the"
                + " block, so Studio didn’t save "
                + source
                + ". "
                + source
                + " on disk still has the block."
                + withoutBlock
                + " Undo the move to put the block back in the tab.";
      };
    }

    private static String cause(SaveStop.Failed failed) {
      return failed.reason() == null ? "" : " (" + failed.reason() + ")";
    }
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
  record Source(String uri, @Nullable Long version, String text, boolean absent) {
    Source(String uri, @Nullable Long version, String text) {
      this(uri, version, text, false);
    }
  }

  private static final Pattern BLOCK_HEAD =
      Pattern.compile("^\\s*[a-z_]+\\s+([A-Za-z_][A-Za-z0-9_]*)\\s*\\{");

  /// The engine may not report an element for the rejected block, so read its declaration.
  public static @Nullable String blockName(@Nullable String text, int line) {
    if (text == null || line < 0) return null;
    var lines = text.split("\n", -1);
    if (line >= lines.length) return null;
    var declared = BLOCK_HEAD.matcher(lines[line]);
    return declared.find() ? declared.group(1) : null;
  }

  /// The type of block a finding is about, from the engine's words, or null.
  static @Nullable String blockType(Diagnostic finding) {
    // The first line may name both the header's own block and the rejected block.
    // Only the last type on that line is the one the diagnostic points at.
    var found = TYPE.matcher(finding.message().lines().findFirst().orElse(""));
    @Nullable String type = null;
    while (found.find()) type = found.group(1);
    return type;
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
  static @Nullable String refusal(
      boolean stale, List<Diagnostic> current, Diagnostic finding, String text) {
    if (stale || !current.contains(finding))
      return "The finding changed before the move. Wait for the check to finish, then try again.";
    var type = blockType(finding);
    if (type == null) return "Studio couldn’t tell which block the finding is about.";
    if (at(text, finding.line(), type) == null)
      return "Studio couldn’t find where the " + type + " block on that line ends.";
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
  static @Nullable Block at(String text, int line, String type) {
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

  /// The two halves of a move, in the order they must reach disk.
  ///
  /// @param addition adds the block at the end of the destination, or is null when the destination
  ///   already holds it, as it does after a move that saved the destination but not the source
  /// @param removal takes the block out of the source
  /// @param moved the block as the destination holds it, in the destination's line ending
  record Plan(@Nullable WorkspaceEdit addition, WorkspaceEdit removal, String moved) {}

  /// The edits that take the block out of one file and add it at the end of the other, in the line
  /// ending the other file uses.
  static Plan plan(Source from, Block block, Source to) {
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
    var removal =
        new WorkspaceEdit(
            List.of(
                change(
                    from,
                    removed,
                    from.text().substring(0, block.start()) + from.text().substring(block.end()))));
    var addition =
        holds(to.text(), moved)
            ? null
            : new WorkspaceEdit(List.of(change(to, added, to.text() + gap + moved)));
    return new Plan(addition, removal, moved);
  }

  /// Whether a file's text has the block, starting on a line of its own, in either line ending. A
  /// second copy of the same block would only make the engine report two elements of one name, so
  /// finding it means an earlier move already added it.
  static boolean holds(String text, String block) {
    var lines = "\n" + text.replace("\r\n", "\n");
    return lines.contains("\n" + block.replace("\r\n", "\n"));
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
