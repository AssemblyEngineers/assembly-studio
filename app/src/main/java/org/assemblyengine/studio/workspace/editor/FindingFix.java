package org.assemblyengine.studio.workspace.editor;

import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServer.DesignCheck;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.serve.WorkspaceEdit.Position;
import org.assemblyengine.studio.serve.WorkspaceEdit.Range;
import org.assemblyengine.studio.serve.WorkspaceEdit.TextEdit;
import org.jspecify.annotations.Nullable;

/// The exact Engine edit is the evidence for a decision. Editor positions and snippets are derived
/// separately, so choosing where to show a finding cannot change its protocol identity.
public record FindingFix(String title, Range reportedRange, String uri, List<TextEdit> edits) {
  private static final int MAX_ACTIONS = 128;
  private static final int MAX_EDITS = 32;
  private static final int MAX_SNIPPET = 64 * 1024;
  public static final int MAX_SOURCE = 1024 * 1024;

  public FindingFix {
    edits = List.copyOf(edits);
  }

  /// One edit of a fix: the range it replaces, with its text before and after.
  public record Snippet(Range range, String before, String after) {}

  /// The fix the engine offers for a finding, or the reason there is none.
  public record Offer(@Nullable FindingFix fix, @Nullable String reason) {}

  private record Inputs(long connection, long sourceRevision, Optional<LanguageContext> context) {}

  /// The engine's state when a fix was requested: its inputs, design check and file versions. A fix
  /// applies only while the state is the same.
  public record Check(
      Inputs inputs,
      long revision,
      Optional<DesignCheck> completed,
      Optional<String> binding,
      Map<String, Integer> bindingVersions,
      Map<String, Integer> versions) {
    public static Check capture(LanguageServer server) {
      return new Check(
          new Inputs(
              server.connectionGeneration(), server.designSourceRevision(), server.chosenContext()),
          server.designCheckRevision(),
          server.completedDesignCheck(),
          server.elementsSnapshot(),
          Map.copyOf(server.elementVersions()),
          Map.copyOf(server.fileVersions()));
    }

    public long connection() {
      return inputs.connection();
    }

    public boolean opened(String file, Check next) {
      // Opening identical text registers exactly one new overlay and requests one new check. Any
      // other input or check belongs to a different decision, even when a diagnostic looks the
      // same.
      if (!inputs.equals(next.inputs) || next.revision != revision + 1) return false;
      var opened = new LinkedHashMap<>(versions);
      return opened.putIfAbsent(file, 1) == null && opened.equals(next.versions);
    }
  }

  /// A file's saved text and the identity of the file it was read from.
  public record SavedText(SitePath.Observation file, String text) {
    public boolean matches(SavedText other) throws IOException {
      if (!text.equals(other.text)) return false;
      file.verify();
      return SitePath.sameIdentity(file.attributes(), other.file.attributes());
    }
  }

  public static SavedText readSaved(Path root, Path file) throws IOException {
    var observation = SitePath.observe(root, file);
    if (observation == null || !observation.attributes().isRegularFile())
      throw new IOException("The finding’s design file is unavailable.");
    if (observation.attributes().size() > MAX_SOURCE)
      throw new IOException("This design file is too large to review here.");
    var bytes = observation.readBytes(MAX_SOURCE);
    var text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
    return new SavedText(observation, text);
  }

  public static Map<String, Object> range(Diagnostic finding) {
    return Map.of(
        "start", Map.of("line", finding.line(), "character", finding.start()),
        "end", Map.of("line", finding.endLine(), "character", finding.end()));
  }

  public static Map<String, Object> request(Path root, Path file, Diagnostic diagnostic) {
    return Map.of(
        "textDocument", Map.of("uri", root.resolve(file).toUri().toString()),
        "range", range(diagnostic),
        "context", Map.of("diagnostics", List.of()));
  }

  public static @Nullable Path file(Diagnostic finding) {
    try {
      var file = Path.of(finding.file());
      return !file.isAbsolute()
              && file.equals(file.normalize())
              && !file.startsWith("..")
              && !file.getName(0).toString().equalsIgnoreCase(".ae")
              && !file.getName(0).toString().equalsIgnoreCase(".ae-world")
              && !finding.file().contains("\\")
              && SitePath.slashed(file).equals(finding.file())
              && file.toString().endsWith(".ae")
          ? file
          : null;
    } catch (IllegalArgumentException | NullPointerException invalid) {
      return null;
    }
  }

  public static Offer read(@Nullable Object reply, Diagnostic diagnostic, Path root, Path file) {
    if (reply == null)
      return new Offer(null, "The engine no longer offers this fix for this finding.");
    if (!(reply instanceof List<?> actions))
      return new Offer(null, "The engine returned an unreadable list of fixes.");
    if (actions.size() > MAX_ACTIONS)
      return new Offer(null, "The engine returned too many fixes to review.");
    Map<?, ?> chosen = null;
    for (var item : actions) {
      if (!(item instanceof Map<?, ?> action) || !matches(action, diagnostic)) continue;
      if (chosen != null) return new Offer(null, "The engine offered more than one matching fix.");
      chosen = action;
    }
    return chosen == null
        ? new Offer(null, "The engine no longer offers this fix for this finding.")
        : readEdit(chosen, diagnostic, root.resolve(file));
  }

  private static boolean matches(Map<?, ?> action, Diagnostic finding) {
    return "quickfix".equals(action.get("kind"))
        && finding.fixTitle().equals(action.get("title"))
        && action.get("diagnostics") instanceof List<?> diagnostics
        && diagnostics.size() <= MAX_ACTIONS
        && diagnostics.stream().anyMatch(value -> matchesDiagnostic(value, finding));
  }

  private static boolean matchesDiagnostic(@Nullable Object value, Diagnostic finding) {
    if (!(value instanceof Map<?, ?> diagnostic)
        || !Objects.equals(finding.code(), diagnostic.get("code"))
        || !Objects.equals(finding.message(), diagnostic.get("message"))
        || !severityMatches(diagnostic.get("severity"), finding.severity())) return false;
    var range = LanguageRange.read(diagnostic.get("range"));
    return range != null
        && range.start().equals(new LanguageRange.Position(finding.line(), finding.start()))
        && range.end().equals(new LanguageRange.Position(finding.endLine(), finding.end()));
  }

  private static boolean severityMatches(@Nullable Object value, int expected) {
    return value == null || value instanceof Number severity && severity.doubleValue() == expected;
  }

  private static Offer readEdit(Map<?, ?> action, Diagnostic finding, Path expected) {
    if (action.containsKey("command") || action.containsKey("disabled"))
      return new Offer(
          null, "This fix is unavailable or needs an engine command. Open its source.");
    if (!(action.get("edit") instanceof Map<?, ?> edit)
        || edit.size() != 1
        || !(edit.get("changes") instanceof Map<?, ?> changes)
        || changes.size() != 1)
      return new Offer(null, "This fix does not edit just one design file. Open its source.");
    var change = changes.entrySet().iterator().next();
    if (!(change.getKey() instanceof String uri) || !names(uri, expected))
      return new Offer(null, "This fix does not edit the finding’s design file. Open its source.");
    var edits = readTextEdits(change.getValue());
    var reported =
        new Range(
            new Position(finding.line(), finding.start()),
            new Position(finding.endLine(), finding.end()));
    return edits == null
        ? new Offer(null, "The engine returned unsupported text changes. Open their source.")
        : new Offer(new FindingFix(finding.fixTitle(), reported, uri, edits), null);
  }

  private static boolean names(String uri, Path expected) {
    try {
      var parsed = URI.create(uri);
      return "file".equals(parsed.getScheme()) && Path.of(parsed).equals(expected);
    } catch (IllegalArgumentException invalid) {
      return false;
    }
  }

  private static @Nullable List<TextEdit> readTextEdits(@Nullable Object value) {
    if (!(value instanceof List<?> items) || items.isEmpty() || items.size() > MAX_EDITS)
      return null;
    var edits = new ArrayList<TextEdit>();
    for (var item : items) {
      if (!(item instanceof Map<?, ?> edit)
          || !edit.keySet().equals(Set.of("range", "newText"))
          || !(edit.get("newText") instanceof String text)
          || text.length() > MAX_SNIPPET
          || !StandardCharsets.UTF_8.newEncoder().canEncode(text)) return null;
      var range = LanguageRange.read(edit.get("range"));
      if (range == null) return null;
      edits.add(new TextEdit(new Range(position(range.start()), position(range.end())), text));
    }
    return edits;
  }

  private static Position position(LanguageRange.Position point) {
    return new Position(point.line(), point.column());
  }

  public List<Snippet> snippets(String text) {
    if (text.length() > MAX_SOURCE)
      throw new IllegalArgumentException("This design file is too large to review here.");
    var snippets = new ArrayList<Snippet>();
    int length = 0;
    for (var edit : edits) {
      var range = edit.range();
      int start = offset(range.start(), text);
      int end = offset(range.end(), text);
      if (start < 0 || end < start)
        throw new IllegalArgumentException("A fix range does not fit the current design text.");
      length += end - start + edit.newText().length();
      if (length > MAX_SNIPPET)
        throw new IllegalArgumentException("This fix changes too much text to review here.");
      if (snippets.stream().anyMatch(other -> overlaps(other.range(), range)))
        throw new IllegalArgumentException(
            "This fix contains overlapping changes. Open its source.");
      snippets.add(new Snippet(range, text.substring(start, end), edit.newText()));
    }
    if (snippets.stream().allMatch(snippet -> snippet.before().equals(snippet.after())))
      throw new IllegalArgumentException("This fix would leave the design text unchanged.");
    return List.copyOf(snippets);
  }

  private static int offset(Position point, String text) {
    return new LanguageRange.Position((int) point.line(), (int) point.character()).offsetIn(text);
  }

  public boolean overlaps(FindingFix other) {
    return edits.stream()
        .anyMatch(
            edit -> other.edits.stream().anyMatch(next -> overlaps(edit.range(), next.range())));
  }

  private static boolean overlaps(Range left, Range right) {
    // An insertion on a replacement boundary still depends on that edge of the original text.
    if (left.start().equals(left.end()) || right.start().equals(right.end()))
      return compare(left.start(), right.end()) <= 0 && compare(right.start(), left.end()) <= 0;
    return compare(left.start(), right.end()) < 0 && compare(right.start(), left.end()) < 0;
  }

  private static int compare(Position left, Position right) {
    int lines = Long.compare(left.line(), right.line());
    return lines == 0 ? Long.compare(left.character(), right.character()) : lines;
  }

  public WorkspaceEdit workspaceEdit(long version) {
    return new WorkspaceEdit(List.of(new WorkspaceEdit.FileEdit(uri, version, edits)));
  }
}
