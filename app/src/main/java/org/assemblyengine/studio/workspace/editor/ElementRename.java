package org.assemblyengine.studio.workspace.editor;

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
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletionException;
import java.util.regex.Pattern;
import org.assemblyengine.studio.contracts.NewerWorld;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.contracts.SourceLines;
import org.assemblyengine.studio.documents.StudioDocument;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.proposal.Annotations;
import org.assemblyengine.studio.serve.WorkspaceEdit.Position;
import org.assemblyengine.studio.serve.WorkspaceEdit.Range;
import org.assemblyengine.studio.serve.WorkspaceEdit.TextEdit;
import org.jspecify.annotations.Nullable;

/// One saved site edit: the declaration, the engine's reference locations and its named data.
public final class ElementRename {
  private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9_]*");
  private static final Path SOLVED = Path.of("data", "solved");
  private static final Path STORES = Path.of("data", "stores");

  private final Path root;
  private final SitePath.Observation siteIdentity;
  private final Map<Path, TextChange> changes;
  private final List<Move> moves;
  private final String declarationFile;
  private final String oldName;
  private final String newName;

  private record TextChange(String before, String after, FileRevision prepared) {}

  private record SavedDesign(FileRevision revision, StudioDocument document) {}

  /// Both identity and metadata matter. A file can be replaced with identical text, or overwritten
  /// in place before the watcher can tell the language server the declaration has changed.
  public record FileRevision(Path root, Path file, SitePath.Observation observed) {
    public void verify() throws IOException {
      var latest = observeDesign(root, file).observed().attributes();
      var original = observed.attributes();
      if (latest.size() != original.size()
          || !latest.lastModifiedTime().equals(original.lastModifiedTime()))
        throw changedOnDisk(file);
      observed.verify();
    }

    StudioDocument read() throws IOException {
      var document = StudioDocument.openGuarded(root, file, observed);
      verify();
      return document;
    }
  }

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
    private final @Nullable String command;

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

    @Nullable String command() {
      return command;
    }

    Refusal(String message, Throwable cause) {
      super(message, cause);
      command = null;
    }
  }

  private ElementRename(
      Path root,
      SitePath.Observation siteIdentity,
      Map<Path, TextChange> changes,
      List<Move> moves,
      String declarationFile,
      String oldName,
      String newName) {
    this.root = root;
    this.siteIdentity = siteIdentity;
    this.changes = changes;
    this.moves = moves;
    this.declarationFile = declarationFile;
    this.oldName = oldName;
    this.newName = newName;
  }

  // The notes the last forward step moved to the new name, which are all a backward step moves.
  private List<String> movedNotes = List.of();

  public static @Nullable String nameProblem(
      String oldName, String newName, List<LanguageServer.Element> elements) {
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
      Map<Path, String> openText,
      long connection)
      throws IOException {
    NewerWorld.requireOlderForm(site);
    var problem = nameProblem(element.name(), newName, lsp.elements());
    if (problem != null) throw new Refusal(problem);
    if (!NAME.matcher(element.name()).matches())
      throw new Refusal(
          "Correct the element’s existing name in the design file before renaming it.");
    // The site folder itself is observed or refused, never reported absent.
    var siteIdentity = Objects.requireNonNull(SitePath.observe(site, Path.of("")));
    siteIdentity.verify();
    var root = site.toRealPath();
    var file = Path.of(element.path());
    var declaration = openDesign(root, file, openText);
    var name = declarationName(declaration.document().text(), element);
    var references = references(lsp, site.resolve(file), name, connection);
    var edits = referenceEdits(site, root, file, name, references, element.name(), newName);
    var changes = new LinkedHashMap<Path, TextChange>();
    for (var entry : edits.entrySet()) {
      var path = entry.getKey();
      var before = path.equals(file) ? declaration : openDesign(root, path, openText);
      var text = before.document().text();
      for (var edit : entry.getValue()) checkSpelling(path, text, edit.range(), element.name());
      changes.put(
          path,
          new TextChange(
              text,
              WorkspaceEditApplier.proposedText(path, text, entry.getValue()),
              before.revision()));
    }
    return new ElementRename(
        root,
        siteIdentity,
        changes,
        namedData(root, element.name(), newName),
        element.path(),
        element.name(),
        newName);
  }

  private static Map<Path, List<TextEdit>> referenceEdits(
      Path site,
      Path root,
      Path file,
      Range name,
      Object references,
      String oldName,
      String newName)
      throws IOException {
    var editsByFile = new LinkedHashMap<Path, List<TextEdit>>();
    boolean hasDeclaration = false;
    for (var item : Json.array(references)) {
      var location = Json.object(Objects.requireNonNull(item));
      var path = referencePath(site, root, (String) Objects.requireNonNull(location.get("uri")));
      var jsonRange = Json.object(Objects.requireNonNull(location.get("range")));
      var range = new Range(position(jsonRange.get("start")), position(jsonRange.get("end")));
      boolean isDeclaration = path.equals(file) && range.equals(name);
      hasDeclaration |= isDeclaration;
      editsByFile
          .computeIfAbsent(path, ignored -> new ArrayList<>())
          .add(new TextEdit(range, newName));
    }
    if (!hasDeclaration)
      throw new Refusal(
          "The engine couldn’t find where " + oldName + " is defined. Check " + file + ".");
    return editsByFile;
  }

  private static void checkSpelling(Path path, String text, Range range, String expected)
      throws IOException {
    int start = offset(text, range.start());
    int end = offset(text, range.end());
    // An older design still has quoted references, and the engine reports the whole string.
    if (start >= 0
        && end - start == expected.length() + 2
        && text.startsWith("\"" + expected + "\"", start))
      throw new Refusal(
          path
              + " refers to "
              + expected
              + " in the older quoted form. Convert the design to the current syntax, then"
              + " submit Rename again.",
          "ae fix");
    if (start < 0 || end - start != expected.length() || !text.startsWith(expected, start))
      throw new Refusal(path + " changed while Studio looked for references. Submit Rename again.");
  }

  private static Object references(LanguageServer lsp, Path file, Range name, long connection)
      throws IOException {
    try {
      return lsp.request(
              "textDocument/references",
              Map.of(
                  "textDocument", Map.of("uri", file.toUri().toString()),
                  "position",
                      Map.of("line", name.start().line(), "character", name.start().character()),
                  "context", Map.of("includeDeclaration", true)),
              connection)
          .join();
    } catch (CompletionException e) {
      throw new Refusal(
          "The engine couldn’t find the references. Submit Rename again when it is ready.", e);
    }
  }

  private static Path referencePath(Path site, Path root, String uri) throws IOException {
    var absolute = Path.of(URI.create(uri)).toAbsolutePath().normalize();
    var lexical = site.toAbsolutePath().normalize();
    if (absolute.startsWith(root)) return root.relativize(absolute);
    if (absolute.startsWith(lexical)) return lexical.relativize(absolute);
    throw new Refusal(
        "Studio can’t rename this element because a file outside the site refers to it.");
  }

  private static Position position(@Nullable Object raw) {
    var value = Json.object(Objects.requireNonNull(raw));
    return new Position(
        (Long) Objects.requireNonNull(value.get("line")),
        (Long) Objects.requireNonNull(value.get("character")));
  }

  public static Range declarationName(String text, LanguageServer.Element element)
      throws IOException {
    var failure = "The definition of " + element.name() + " changed. Check its design file.";
    var start = new Position(element.first(), element.firstCharacter());
    int kind = offset(text, start);
    var word = element.kind();
    if (kind < 0 || !text.startsWith(word, kind)) throw new Refusal(failure);
    int endOfKind = kind + word.length();
    int name = skipLayout(text, endOfKind);
    var spelling = declarationSpelling(text, name, element);
    int endOfName = name + spelling.length();
    if (name == endOfKind || !text.startsWith(spelling, name)) throw new Refusal(failure);
    int brace = skipLayout(text, endOfName);
    if (brace == text.length() || text.charAt(brace) != '{') throw new Refusal(failure);
    long line = start.line();
    int column = (int) start.character();
    for (int index = kind; index < name; index++) {
      if (SourceLines.endsLine(text, index)) {
        line++;
        column = 0;
      } else column++;
    }
    return new Range(new Position(line, column), new Position(line, column + spelling.length()));
  }

  // Solve owners use the same lookup. The engine identifies a world element by its full name
  // even when the declaration spells only the local part.
  private static String declarationSpelling(String text, int start, LanguageServer.Element element)
      throws IOException {
    var full = element.name();
    int dot = full.indexOf('.');
    if (dot < 0) return full;
    var assembly = full.substring(0, dot);
    var local = full.substring(dot + 1);
    var file = Path.of(element.path());
    if (!NAME.matcher(assembly).matches()
        || !NAME.matcher(local).matches()
        || file.getNameCount() < 2
        || !file.startsWith(assembly)
        || !file.normalize().equals(file)
        || file.equals(Path.of(assembly, "assembly.ae")))
      throw new Refusal("Check the design file for " + full + ".");
    return text.startsWith(full, start) ? full : local;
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
    return SourceLines.offset(text, position.line(), position.character());
  }

  static FileRevision observeDesign(Path root, Path file) throws IOException {
    NewerWorld.requireOlderForm(root);
    if (file.isAbsolute()
        || file.startsWith("..")
        || !file.normalize().equals(file)
        || !file.toString().endsWith(".ae")
        || file.getName(0).toString().equalsIgnoreCase("data")
        || file.equals(Path.of("site.ae"))) throw new Refusal(file + " is not a design file.");
    for (int index = 0; index < file.getNameCount() - 1; index++)
      if (file.getName(index).toString().startsWith("."))
        throw new Refusal(
            "Studio can’t update the reference in "
                + file
                + " because it is in a locked library or a hidden folder.");
    var observed = SitePath.observe(root, file);
    if (observed == null || !observed.attributes().isRegularFile())
      throw new Refusal("Studio couldn’t find a saved design file at " + file + ".");
    return new FileRevision(root, file, observed);
  }

  private static SavedDesign openDesign(Path root, Path file, Map<Path, String> openText)
      throws IOException {
    var revision = observeDesign(root, file);
    var document = revision.read();
    var expected = openText.get(file);
    if (expected != null && !expected.equals(document.text()))
      throw new Refusal(file + " changed on disk. Reload it before renaming the element.");
    return new SavedDesign(revision, document);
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
          "Studio can’t move "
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
      throw new Refusal("Studio couldn’t find a saved file at " + file + ".");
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

  private static SitePath.@Nullable Observation dataDirectory(Path root, Path file)
      throws IOException {
    var entry = SitePath.observe(root, file);
    if (entry != null && !entry.attributes().isDirectory())
      throw new Refusal(file + " is not a folder.");
    return entry;
  }

  private static @Nullable BasicFileAttributes attributes(Path root, Path file) throws IOException {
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

  String oldName() {
    return oldName;
  }

  String newName() {
    return newName;
  }

  String expected(Path file, boolean forward) {
    // Only the files this rename changes are asked for.
    var change = Objects.requireNonNull(changes.get(file));
    return forward ? change.before() : change.after();
  }

  @FunctionalInterface
  interface Admission {
    void verify() throws IOException;
  }

  Map<Path, StudioDocument> commit(Admission admission) throws IOException {
    return apply(
        true,
        null,
        () -> {
          for (var change : changes.values()) change.prepared().verify();
          admission.verify();
        });
  }

  void checkDiscard(DesignHistory.@Nullable Discard discard) throws IOException {
    checkedDocuments(false, discard);
  }

  Map<Path, StudioDocument> replay(
      boolean forward, DesignHistory.@Nullable Discard discard, Admission admission)
      throws IOException {
    return apply(forward, discard, admission);
  }

  /// Rechecks the inputs of each direction and rolls back completed steps on failure.
  private Map<Path, StudioDocument> apply(
      boolean forward, DesignHistory.@Nullable Discard discard, Admission admission)
      throws IOException {
    var documents = checkedDocuments(forward, discard);
    var moved = new ArrayList<Move>();
    var saved = new LinkedHashMap<Path, @Nullable FileRevision>();
    admission.verify();
    try {
      for (var move : moves) {
        move(move, forward);
        moved.add(move);
      }
      for (var entry : documents.entrySet()) {
        var path = entry.getKey();
        var design = entry.getValue();
        design.revision().verify();
        save(path, design.document(), expected(path, !forward));
        // A write is already committed even if we cannot safely observe its replacement.
        saved.put(path, null);
        saved.put(path, observeDesign(root, path));
      }
      verifyWritten(saved, forward);
      // Notes on the element follow its declaration both ways, last, so a refused note file
      // undoes the rename above rather than leaving notes on a name that no longer exists.
      if (forward)
        movedNotes = Annotations.renameElement(root, declarationFile, oldName, newName, null);
      else Annotations.renameElement(root, declarationFile, newName, oldName, movedNotes);
    } catch (IOException | RuntimeException failed) {
      rollback(forward, discard, documents, moved, saved, failed);
      throw failed;
    }
    var written = new LinkedHashMap<Path, StudioDocument>();
    documents.forEach((path, design) -> written.put(path, design.document()));
    return written;
  }

  private void verifyWritten(Map<Path, @Nullable FileRevision> saved, boolean forward)
      throws IOException {
    for (var entry : saved.entrySet())
      // A write that couldn't be observed again threw before this check.
      if (!Objects.requireNonNull(entry.getValue())
          .read()
          .text()
          .equals(expected(entry.getKey(), !forward))) throw changedOnDisk(entry.getKey());
    for (var move : moves) checkMove(move, !forward);
  }

  private void rollback(
      boolean forward,
      DesignHistory.@Nullable Discard discard,
      Map<Path, SavedDesign> documents,
      List<Move> moved,
      LinkedHashMap<Path, @Nullable FileRevision> saved,
      Exception failed)
      throws Refusal {
    var unrestored = new ArrayList<Path>();
    for (var entry : saved.reversed().entrySet()) {
      var path = entry.getKey();
      try {
        var written = entry.getValue();
        if (written == null) throw changedOnDisk(path);
        written.verify();
        // Every saved file is one of the documents read for this step.
        var document = Objects.requireNonNull(documents.get(path)).document();
        save(path, document, inputText(path, forward, discard));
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
          "Studio couldn’t finish the rename or restore "
              + unrestored
              + ". Check those files before trying again."
              + (NewerWorld.stopped(failed) ? " " + NewerWorld.ADVICE : ""),
          failed);
  }

  private String inputText(Path path, boolean forward, DesignHistory.@Nullable Discard discard) {
    return discard != null && path.equals(discard.file())
        ? discard.laterText()
        : expected(path, forward);
  }

  private Map<Path, SavedDesign> checkedDocuments(
      boolean forward, DesignHistory.@Nullable Discard discard) throws IOException {
    NewerWorld.requireOlderForm(root);
    if (discard != null && (forward || !changes.containsKey(discard.file())))
      throw new Refusal("Studio doesn’t have the earlier text of " + discard.file() + ".");
    siteIdentity.verify();
    requireReservedSpelling(root);
    var documents = new LinkedHashMap<Path, SavedDesign>();
    for (var path : changes.keySet()) {
      var document = openDesign(root, path, Map.of());
      if (!document.document().text().equals(inputText(path, forward, discard)))
        throw changedOnDisk(path);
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

  private static Refusal changedOnDisk(Path path) {
    return new Refusal(path + " changed on disk. Reload it before trying again.");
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
                "Studio couldn’t find a saved file at " + root.relativize(child) + ".");
        }
      }
    }
    var to = move.target(forward);
    SitePath.requireWritable(root, to);
    if (attributes(root, to) != null) throw taken(to);
  }

  private void move(Move move, boolean forward) throws IOException {
    NewerWorld.requireOlderForm(root);
    siteIdentity.verify();
    checkMove(move, forward);
    Files.move(root.resolve(move.source(forward)), root.resolve(move.target(forward)));
  }
}
