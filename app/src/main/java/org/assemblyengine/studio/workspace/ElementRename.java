package org.assemblyengine.studio.workspace;

import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletionException;
import java.util.regex.Pattern;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.documents.StudioDocument;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.serve.WorkspaceEdit.Position;
import org.assemblyengine.studio.serve.WorkspaceEdit.Range;
import org.assemblyengine.studio.serve.WorkspaceEdit.TextEdit;

/// One saved site edit: the declaration, the engine's reference locations and its named data.
final class ElementRename {
  private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9_]*");
  private static final Path SOLVED = Path.of("data", "solved");
  private static final Path STORES = Path.of("data", "stores");

  private final Path root;
  private final Map<Path, TextChange> changes;
  private final List<Move> moves;

  private record TextChange(String before, String after) {}

  private record Move(
      Path from,
      Path to,
      boolean directory,
      BasicFileAttributes identity,
      Map<Path, String> digests) {
    Path source(boolean forward) {
      return forward ? from : to;
    }

    Path target(boolean forward) {
      return forward ? to : from;
    }
  }

  static final class Refusal extends IOException {
    private final String command;

    Refusal(String message) {
      super(message);
      command = null;
    }

    /// A refusal the builder can only get past by running `command`, which Studio shows and does
    /// not run.
    Refusal(String message, String command) {
      super(message);
      this.command = command;
    }

    String command() {
      return command;
    }

    Refusal(String message, Throwable cause) {
      super(message, cause);
      command = null;
    }
  }

  private ElementRename(
      Path root, Map<Path, TextChange> changes, List<Move> moves, String oldName, String newName) {
    this.root = root;
    this.changes = changes;
    this.moves = moves;
    this.oldName = oldName;
    this.newName = newName;
  }

  private final String oldName, newName;
  // The notes the last forward step moved to the new name, which are all a backward step moves.
  private List<String> movedNotes = List.of();

  static String nameProblem(String oldName, String newName, List<LanguageServer.Element> elements) {
    if (!NAME.matcher(newName).matches())
      return "Start with a lowercase letter. Use only lowercase letters, digits and underscores.";
    if (oldName.equals(newName)) return "Enter a different name.";
    for (var element : elements)
      if (element.name().equals(newName))
        return "An element named " + newName + " already exists. Choose a different name.";
    return null;
  }

  static ElementRename prepare(
      Path site,
      LanguageServer lsp,
      LanguageServer.Element element,
      String newName,
      Map<Path, String> openText)
      throws IOException {
    var problem = nameProblem(element.name(), newName, lsp.elements());
    if (problem != null) throw new Refusal(problem);
    if (!NAME.matcher(element.name()).matches())
      throw new Refusal(
          "Correct the element's existing name in the design file before renaming it.");
    SitePath.observe(site, Path.of("")).verify();
    var root = site.toRealPath();
    var file = Path.of(element.path());
    var declaration = openDesign(root, file, openText);
    var name = declarationName(declaration.text(), element);
    var references = references(lsp, site.resolve(file), name);
    var editsByFile = new LinkedHashMap<Path, List<TextEdit>>();
    boolean hasDeclaration = false;
    for (var item : Json.array(references)) {
      var location = Json.object(item);
      var path = referencePath(site, root, (String) location.get("uri"));
      var jsonRange = Json.object(location.get("range"));
      var range = new Range(position(jsonRange.get("start")), position(jsonRange.get("end")));
      boolean isDeclaration = path.equals(file) && range.equals(name);
      hasDeclaration |= isDeclaration;
      editsByFile
          .computeIfAbsent(path, ignored -> new ArrayList<>())
          .add(new TextEdit(range, newName));
    }
    if (!hasDeclaration)
      throw new Refusal(
          "The engine couldn't find where " + element.name() + " is defined. Check " + file + ".");

    var changes = new LinkedHashMap<Path, TextChange>();
    // A reference is a bare word, the same spelling as the declaration (tuned syntax).
    for (var entry : editsByFile.entrySet()) {
      var path = entry.getKey();
      var before = path.equals(file) ? declaration.text() : openDesign(root, path, openText).text();
      for (var edit : entry.getValue()) {
        var expected = element.name();
        int start = offset(before, edit.range().start());
        int end = offset(before, edit.range().end());
        // A design not yet converted still has quoted references, and the engine reports the
        // whole string. Say so, rather than blaming a change that did not happen.
        if (start >= 0
            && end - start == expected.length() + 2
            && before.startsWith("\"" + expected + "\"", start))
          throw new Refusal(
              path
                  + " refers to "
                  + expected
                  + " in the older quoted form. Convert the design to the current syntax, then"
                  + " submit Rename again.",
              "ae fix");
        if (start < 0 || end - start != expected.length() || !before.startsWith(expected, start))
          throw new Refusal(
              path + " changed while Studio looked for references. Submit Rename again.");
      }
      var after = WorkspaceEditApplier.proposedText(path, before, entry.getValue());
      changes.put(path, new TextChange(before, after));
    }
    return new ElementRename(
        root, changes, namedData(root, element.name(), newName), element.name(), newName);
  }

  private static Object references(LanguageServer lsp, Path file, Range name) throws IOException {
    try {
      return lsp.request(
              "textDocument/references",
              Map.of(
                  "textDocument", Map.of("uri", file.toUri().toString()),
                  "position",
                      Map.of("line", name.start().line(), "character", name.start().character()),
                  "context", Map.of("includeDeclaration", true)))
          .join();
    } catch (CompletionException e) {
      throw new Refusal(
          "The engine couldn't find the references. Submit Rename again when it is ready.", e);
    }
  }

  private static Path referencePath(Path site, Path root, String uri) throws IOException {
    var absolute = Path.of(URI.create(uri)).toAbsolutePath().normalize();
    var lexical = site.toAbsolutePath().normalize();
    if (absolute.startsWith(root)) return root.relativize(absolute);
    if (absolute.startsWith(lexical)) return lexical.relativize(absolute);
    throw new Refusal(
        "Studio can't rename this element because a file outside the site refers to it.");
  }

  private static Position position(Object raw) {
    var value = Json.object(raw);
    return new Position((Long) value.get("line"), (Long) value.get("character"));
  }

  static Range declarationName(String text, LanguageServer.Element element) throws IOException {
    var failure = "The definition of " + element.name() + " changed. Check its design file.";
    var start = new Position(element.first(), element.firstCharacter());
    int kind = offset(text, start);
    var word = element.kind();
    if (kind < 0 || !text.startsWith(word, kind)) throw new Refusal(failure);
    int endOfKind = kind + word.length();
    int name = skipLayout(text, endOfKind);
    int endOfName = name + element.name().length();
    if (name == endOfKind || !text.startsWith(element.name(), name)) throw new Refusal(failure);
    int brace = skipLayout(text, endOfName);
    if (brace == text.length() || text.charAt(brace) != '{') throw new Refusal(failure);
    long line = start.line();
    int column = (int) start.character();
    for (int index = kind; index < name; index++) {
      if (text.charAt(index) == '\n') {
        line++;
        column = 0;
      } else column++;
    }
    return new Range(
        new Position(line, column), new Position(line, column + element.name().length()));
  }

  private static int skipLayout(String text, int at) {
    while (at < text.length()) {
      char next = text.charAt(at);
      if (next != ' ' && next != '\t' && next != '\r' && next != '\n') break;
      at++;
    }
    return at;
  }

  private static int offset(String text, Position position) {
    if (position.line() < 0 || position.character() < 0) return -1;
    int start = 0;
    for (long line = 0; line < position.line(); line++) {
      int next = text.indexOf('\n', start);
      if (next < 0) return -1;
      start = next + 1;
    }
    int end = text.indexOf('\n', start);
    if (end < 0) end = text.length();
    if (end > start && text.charAt(end - 1) == '\r') end--;
    return position.character() <= end - start ? start + (int) position.character() : -1;
  }

  private static StudioDocument openDesign(Path root, Path file, Map<Path, String> openText)
      throws IOException {
    if (file.isAbsolute()
        || file.startsWith("..")
        || !file.normalize().equals(file)
        || !file.toString().endsWith(".ae")
        || file.getName(0).toString().equalsIgnoreCase("data")
        || file.equals(Path.of("site.ae"))) throw new Refusal(file + " is not a design file.");
    for (int index = 0; index < file.getNameCount() - 1; index++)
      if (file.getName(index).toString().startsWith("."))
        throw new Refusal(
            "Studio can't update the reference in "
                + file
                + " because it is in a locked library or a hidden folder.");
    var observed = SitePath.observe(root, file);
    if (observed == null || !observed.attributes().isRegularFile())
      throw new Refusal("Studio couldn't find a saved design file at " + file + ".");
    var document = StudioDocument.openGuarded(root, file, observed);
    var expected = openText.get(file);
    if (expected != null && !expected.equals(document.text()))
      throw new Refusal(file + " changed on disk. Reload it before renaming the element.");
    return document;
  }

  private static List<Move> namedData(Path root, String oldName, String newName)
      throws IOException {
    var moves = new ArrayList<Move>();
    requireReservedSpelling(root);
    var solved = dataDirectory(root, SOLVED);
    if (solved != null) {
      var oldPrefix = oldName + ".";
      var newPrefix = newName + ".";
      try (var entries = Files.newDirectoryStream(root.resolve(SOLVED))) {
        for (var entry : entries) {
          var name = entry.getFileName().toString();
          if (name.startsWith(newPrefix)) throw taken(SOLVED.resolve(name));
          if (name.startsWith(oldPrefix))
            moves.add(
                move(
                    root,
                    SOLVED.resolve(name),
                    SOLVED.resolve(newName + name.substring(oldName.length())),
                    false));
        }
        solved.verify();
      }
    }
    var stores = dataDirectory(root, STORES);
    if (stores != null) {
      try (var components = Files.newDirectoryStream(root.resolve(STORES))) {
        for (var entry : components) {
          var component = STORES.resolve(entry.getFileName());
          var stored = attributes(root, component);
          if (stored == null || !stored.isDirectory()) continue;
          var from = component.resolve(oldName);
          if (attributes(root, from) != null)
            moves.add(move(root, from, component.resolve(newName), true));
        }
        stores.verify();
      }
    }
    var targets = new ArrayList<String>();
    for (var move : moves) targets.add(move.to().toString().replace('\\', '/'));
    SitePath.requireNoFileDirectoryCollision(targets);
    return List.copyOf(moves);
  }

  private static IOException taken(Path path) {
    return new Refusal(path + " already exists. Choose a different name.");
  }

  private static Move move(Path root, Path from, Path to, boolean directory) throws IOException {
    var entry = attributes(root, from);
    if (entry == null || !(directory ? entry.isDirectory() : entry.isRegularFile()))
      throw new Refusal(
          "Studio can't move "
              + from
              + " because it is no longer a "
              + (directory ? "folder." : "file."));
    return new Move(from, to, directory, entry, digests(root, from, directory));
  }

  private static Map<Path, String> digests(Path root, Path file, boolean directory)
      throws IOException {
    if (!directory) return Map.of(Path.of(""), digest(root, file));
    var entries = new LinkedHashMap<Path, String>();
    try (var children = Files.newDirectoryStream(root.resolve(file))) {
      for (Path child : children) {
        Path name = child.getFileName();
        entries.put(name, digest(root, file.resolve(name)));
      }
    }
    return entries;
  }

  private static String digest(Path root, Path file) throws IOException {
    var observation = SitePath.observe(root, file);
    if (observation == null || !observation.attributes().isRegularFile())
      throw new Refusal("Studio couldn't find a saved file at " + file + ".");
    try {
      var hash = MessageDigest.getInstance("SHA-256");
      observation.read(input -> {
        new DigestInputStream(input, hash).transferTo(OutputStream.nullOutputStream());
        return null;
      });
      return HexFormat.of().formatHex(hash.digest());
    } catch (NoSuchAlgorithmException impossible) {
      throw new IllegalStateException(impossible);
    }
  }

  private static SitePath.Observation dataDirectory(Path root, Path file) throws IOException {
    var entry = SitePath.observe(root, file);
    if (entry != null && !entry.attributes().isDirectory())
      throw new Refusal(file + " is not a folder.");
    return entry;
  }

  private static BasicFileAttributes attributes(Path root, Path file) throws IOException {
    var entry = SitePath.observe(root, file);
    return entry == null ? null : entry.attributes();
  }

  private static void requireReservedSpelling(Path root) throws IOException {
    SitePath.requireWritable(root, SOLVED);
    SitePath.requireWritable(root, STORES);
  }

  Set<Path> files() {
    return changes.keySet();
  }

  String expected(Path file, boolean forward) {
    var change = changes.get(file);
    return forward ? change.before() : change.after();
  }

  /// Rechecks the saved files before each direction and rolls back completed steps on failure.
  Map<Path, StudioDocument> apply(boolean forward) throws IOException {
    return apply(forward, null);
  }

  void checkDiscard(DesignHistory.Discard discard) throws IOException {
    checkedDocuments(false, discard);
  }

  Map<Path, StudioDocument> apply(boolean forward, DesignHistory.Discard discard)
      throws IOException {
    var documents = checkedDocuments(forward, discard);
    var moved = new ArrayList<Move>();
    var saved = new ArrayList<Path>();
    try {
      for (var move : moves) {
        move(move, forward);
        moved.add(move);
      }
      for (var entry : documents.entrySet()) {
        save(entry.getKey(), entry.getValue(), expected(entry.getKey(), !forward));
        saved.add(entry.getKey());
      }
      // Notes on the element follow its declaration both ways, last, so a refused note file
      // undoes the rename above rather than leaving notes on a name that no longer exists.
      if (forward)
        movedNotes =
            org.assemblyengine.studio.proposal.Annotations.renameElement(
                root, oldName, newName, null);
      else
        org.assemblyengine.studio.proposal.Annotations.renameElement(
            root, newName, oldName, movedNotes);
    } catch (IOException | RuntimeException failed) {
      var unrestored = new ArrayList<Path>();
      for (var path : saved.reversed()) {
        try {
          save(path, documents.get(path), inputText(path, forward, discard));
        } catch (IOException | RuntimeException restoreFailed) {
          unrestored.add(path);
          failed.addSuppressed(restoreFailed);
        }
      }
      for (var move : moved.reversed()) {
        try {
          move(move, !forward);
        } catch (IOException | RuntimeException restoreFailed) {
          unrestored.add(move.source(forward));
          failed.addSuppressed(restoreFailed);
        }
      }
      if (!unrestored.isEmpty())
        throw new Refusal(
            "Studio couldn't finish the rename or restore "
                + unrestored
                + ". Check those files before trying again.",
            failed);
      throw failed;
    }
    return documents;
  }

  private String inputText(Path path, boolean forward, DesignHistory.Discard discard) {
    return discard != null && path.equals(discard.file())
        ? discard.laterText()
        : expected(path, forward);
  }

  private Map<Path, StudioDocument> checkedDocuments(boolean forward, DesignHistory.Discard discard)
      throws IOException {
    if (discard != null && (forward || !changes.containsKey(discard.file())))
      throw new Refusal("Studio doesn't have the earlier text of " + discard.file() + ".");
    requireReservedSpelling(root);
    var documents = new LinkedHashMap<Path, StudioDocument>();
    for (var path : changes.keySet()) {
      var document = openDesign(root, path, Map.of());
      if (!document.text().equals(inputText(path, forward, discard)))
        throw new Refusal(path + " changed on disk. No files changed.");
      documents.put(path, document);
    }
    for (var move : moves) {
      checkMove(move, forward);
      if (discard != null
          && !move.digests().equals(digests(root, move.source(forward), move.directory())))
        throw new Refusal(move.source(forward) + " changed on disk. No files changed.");
    }
    return documents;
  }

  private static void save(Path path, StudioDocument document, String text) throws IOException {
    document.setText(text);
    if (document.save() != StudioDocument.SaveResult.SAVED)
      throw new Refusal(path + " changed on disk. It was not overwritten.");
  }

  private void checkMove(Move move, boolean forward) throws IOException {
    var from = move.source(forward);
    var entry = attributes(root, from);
    if (entry == null
        || !(move.directory() ? entry.isDirectory() : entry.isRegularFile())
        || !SitePath.sameIdentity(move.identity(), entry))
      throw new Refusal(from + " changed on disk. It was not moved.");
    if (move.directory()) {
      try (var children = Files.newDirectoryStream(root.resolve(from))) {
        for (var child : children) {
          var file = attributes(root, root.relativize(child));
          if (file == null || !file.isRegularFile())
            throw new Refusal(
                "Studio couldn't find a saved file at " + root.relativize(child) + ".");
        }
      }
    }
    var to = move.target(forward);
    SitePath.requireWritable(root, to);
    if (attributes(root, to) != null) throw taken(to);
  }

  private void move(Move move, boolean forward) throws IOException {
    checkMove(move, forward);
    Files.move(root.resolve(move.source(forward)), root.resolve(move.target(forward)));
  }
}
