package org.assemblyengine.studio.findings;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.studio.contracts.EngineFinding;
import org.assemblyengine.studio.contracts.FindingCells;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.LanguageServer.CatalogEntry;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic;
import org.assemblyengine.studio.lsp.SolveStanding;
import org.jspecify.annotations.Nullable;

/// Findings from one source, in the engine's order, filtered and grouped for the findings list.
///
/// Messages stay the engine's, word for word; nothing here rewrites one. Every method is a pure
/// function of the site it is given.
public final class Findings {
  /// The severity of an error.
  public static final String ERROR = "error";

  /// The severity of a finding that leaves the plan valid.
  public static final String WARNING = "warning";

  /// The lowest severity.
  public static final String INFO = "info";

  /// The design is valid but its local solved result must be generated again.
  public static final String NEEDS_SOLVE = "needs solve";

  /// The event contract does not assign a severity.
  public static final String UNSPECIFIED = "unspecified";

  /// Every severity, most severe first. The order is the order the list's toggles appear in.
  public static final List<String> SEVERITIES =
      List.of(ERROR, WARNING, NEEDS_SOLVE, INFO, UNSPECIFIED);

  /// Where findings come from.
  public enum Source {
    /// The language server's diagnostics, then recorded plan findings.
    LIVE_AND_PLAN,
    /// The language server's diagnostics only.
    LIVE,
    /// Recorded plan findings only.
    PLAN,
    /// The findings of the latest receipt's check run.
    CHECK
  }

  /// One finding as the list shows it, with the group it sits in.
  ///
  /// @param group the title of the group the finding is listed under
  /// @param severity one of [Findings#SEVERITIES]
  /// @param code the finding code, such as `AE3004`
  /// @param name the code's name in the engine's catalog, or empty when the catalog has none
  /// @param cause the engine's cause, or null when it gave none
  /// @param message the engine's message, word for word
  /// @param place where the finding is: `path:line:column` for a diagnostic, otherwise the engine's
  ///   own place
  /// @param diagnostic the language server diagnostic this finding came from, or null for a finding
  ///   of a plan or a check, which has no position in an open file
  /// @param cells the world cells the finding points at, none for most findings
  public record Finding(
      String group,
      String severity,
      String code,
      String name,
      @Nullable String cause,
      String message,
      String place,
      @Nullable Diagnostic diagnostic,
      @Nullable EngineFinding engineFinding,
      FindingCells cells) {
    public Finding {
      name = name == null ? "" : name;
      if (cells == null) cells = FindingCells.none();
    }

    /// A finding whose cells, if any, are those of its diagnostic or its event.
    public Finding(
        String group,
        String severity,
        String code,
        @Nullable String name,
        @Nullable String cause,
        String message,
        String place,
        @Nullable Diagnostic diagnostic,
        @Nullable EngineFinding engineFinding) {
      this(
          group,
          severity,
          code,
          name == null ? "" : name,
          cause,
          message,
          place,
          diagnostic,
          engineFinding,
          engineFinding != null
              ? engineFinding.cells()
              : diagnostic != null ? diagnostic.cells() : FindingCells.none());
    }

    public Finding(
        String group,
        String severity,
        String code,
        @Nullable String name,
        @Nullable String cause,
        String message,
        String place,
        @Nullable Diagnostic diagnostic) {
      this(group, severity, code, name, cause, message, place, diagnostic, null);
    }

    public @Nullable SourceLocation sourceLocation() {
      return SourceLocation.from(engineFinding);
    }

    /// Whether this finding is an error.
    public boolean isError() {
      return severity.equals(ERROR);
    }

    /// Whether this finding stops a plan. An error in a kit file does not: a kit no member names
    /// refuses nothing, and one a member names puts its own error in the design file.
    public boolean stopsPlan() {
      return isError() && (diagnostic == null || !SolveStanding.inKit(diagnostic));
    }
  }

  /// A position supplied by an event, after syntactic path and coordinate validation. The editor
  /// must still check containment, symlinks and bounds against the current document.
  public record SourceLocation(@Nullable Path path, int line, int column) {
    private static @Nullable SourceLocation from(@Nullable EngineFinding finding) {
      if (finding == null) return null;
      Long line = finding.line();
      Long column = finding.column();
      if (line == null || column == null || !editorCoordinate(line) || !editorCoordinate(column))
        return null;
      var path = relativeSourcePath(finding.path());
      return path == null ? null : new SourceLocation(path, line.intValue(), column.intValue());
    }

    private static boolean editorCoordinate(long coordinate) {
      return coordinate >= 1 && coordinate <= Integer.MAX_VALUE;
    }

    private static @Nullable Path relativeSourcePath(@Nullable String source) {
      // A finding must name the same relative path on every host.
      if (source == null || source.contains("\\") || source.matches("^[A-Za-z]:.*")) return null;
      try {
        Path path = Path.of(source);
        if (path.isAbsolute() || path.toString().isEmpty()) return null;
        for (Path part : path) {
          if (part.toString().equals("..") || part.toString().equals(".")) return null;
        }
        return path;
      } catch (InvalidPathException e) {
        return null;
      }
    }
  }

  /// Maps the event contract in its original order without assigning catalog severity.
  public static List<Finding> fromEngine(List<EngineFinding> findings) {
    return findings.stream()
        .map(f -> {
          String place = f.path() == null ? "" : f.path();
          if (f.line() != null) place += ":" + f.line() + ":" + f.column();
          return new Finding(
              "Command result",
              UNSPECIFIED,
              f.code(),
              f.name() == null ? "" : f.name(),
              f.cause(),
              f.message(),
              place,
              null,
              f);
        })
        .toList();
  }

  /// A group of findings that share a source file, plan or check.
  ///
  /// @param title what the findings are listed under: a file path, or a plan or check label
  /// @param note a line on where the group's findings come from, shown beside the title
  /// @param findings the group's findings, in the engine's order
  public record Group(String title, String note, List<Finding> findings) {
    public Group {
      findings = List.copyOf(findings);
    }
  }

  private Findings() {}

  /// The label of a source for this site, as the source picker shows it.
  public static String label(DemoSite site, Source source) {
    return switch (source) {
      case LIVE_AND_PLAN -> "Live findings and saved plan";
      case LIVE -> "Live findings";
      case PLAN -> "Saved plan";
      case CHECK ->
          site.receipts().isEmpty() ? "Latest check" : "Check of " + site.receipts().getFirst();
    };
  }

  /// The findings of a source, in the engine's order: path, line, column, code.
  ///
  /// When the source holds several kinds, diagnostics come before plan findings.
  public static List<Finding> of(DemoSite site, Source source) {
    var out = new ArrayList<Finding>();

    if (source == Source.LIVE || source == Source.LIVE_AND_PLAN) {
      out.addAll(diagnosticFindings(site));
    }
    if (source == Source.PLAN || source == Source.LIVE_AND_PLAN) {
      out.addAll(planFindings(site));
    }
    if (source == Source.CHECK) {
      out.addAll(checkFindings(site));
    }

    return out;
  }

  /// The findings whose severity is shown and whose code, name or message holds the text.
  ///
  /// The match ignores case and surrounding blanks; an empty text matches every finding.
  public static List<Finding> filter(List<Finding> findings, Set<String> severities, String text) {
    var needle = text.trim().toLowerCase(Locale.ROOT);

    return findings.stream()
        .filter(f -> severities.contains(f.severity()))
        .filter(f -> needle.isEmpty() || holdsText(f, needle))
        .toList();
  }

  /// Counts by severity, one entry for each of [#SEVERITIES] in that order.
  public static Map<String, Integer> counts(List<Finding> findings) {
    var out = new LinkedHashMap<String, Integer>();
    for (var severity : SEVERITIES) {
      var count = findings.stream().filter(f -> f.severity().equals(severity)).count();
      out.put(severity, (int) count);
    }

    return out;
  }

  /// Groups the findings in first-seen order, each with a note on its source.
  public static List<Group> group(DemoSite site, List<Finding> findings) {
    var byGroup = new LinkedHashMap<String, List<Finding>>();
    for (var finding : findings) {
      byGroup.computeIfAbsent(finding.group(), title -> new ArrayList<>()).add(finding);
    }

    var versions = site.lsp().fileVersions();
    var out = new ArrayList<Group>();
    for (var entry : byGroup.entrySet()) {
      var title = entry.getKey();
      var members = entry.getValue();
      out.add(new Group(title, groupNote(title, members, versions), members));
    }

    return out;
  }

  /// The part of a slash-separated path after its last slash.
  public static String baseName(String path) {
    return path.substring(path.lastIndexOf('/') + 1);
  }

  /// The finding as the engine's events carry one: a JSON object with its keys in code point order
  /// and no insignificant whitespace.
  ///
  /// A diagnostic is placed by `path`, `line` and `column` (1-based); any other finding by `place`.
  /// `cause` appears only when the engine gave one.
  public static String toJson(Finding finding) {
    var members = new TreeMap<String, Object>();
    members.put("code", finding.code());
    members.put("message", finding.message());
    if (finding.cause() != null) {
      members.put("cause", finding.cause());
    }

    var diagnostic = finding.diagnostic();
    var engine = finding.engineFinding();
    if (engine != null) {
      if (engine.path() != null) members.put("path", engine.path());
      if (engine.line() != null) {
        members.put("line", engine.line());
        members.put("column", engine.column());
      }
      if (engine.name() != null) members.put("name", engine.name());
    } else if (diagnostic == null) {
      members.put("place", finding.place());
    } else {
      members.put("path", diagnostic.file());
      members.put("line", diagnostic.line() + 1);
      members.put("column", diagnostic.start() + 1);
    }

    var out = new StringBuilder("{");
    for (var member : members.entrySet()) {
      if (out.length() > 1) {
        out.append(',');
      }
      out.append(quote(member.getKey())).append(':');
      if (member.getValue() instanceof Number number) {
        out.append(number);
      } else {
        out.append(quote((String) member.getValue()));
      }
    }

    return out.append('}').toString();
  }

  private static List<Finding> diagnosticFindings(DemoSite site) {
    var ordered =
        site.lsp().diagnostics().stream()
            .sorted(
                Comparator.comparing(Diagnostic::file)
                    .thenComparingInt(Diagnostic::line)
                    .thenComparingInt(Diagnostic::start)
                    .thenComparing(Diagnostic::code))
            .toList();

    return ordered.stream().map(Findings::fromDiagnostic).toList();
  }

  public static Finding fromDiagnostic(Diagnostic diagnostic) {
    var severity =
        SolveStanding.of(diagnostic).needed() ? NEEDS_SOLVE : diagnostic.error() ? ERROR : WARNING;
    var place = diagnostic.file() + ":" + (diagnostic.line() + 1) + ":" + (diagnostic.start() + 1);
    return new Finding(
        diagnostic.file(),
        severity,
        diagnostic.code(),
        diagnostic.name(),
        diagnostic.cause(),
        diagnostic.message(),
        place,
        diagnostic);
  }

  private static List<Finding> planFindings(DemoSite site) {
    var group = label(site, Source.PLAN);

    var out = new ArrayList<Finding>();
    for (var f : site.lsp().planFindings()) {
      out.add(
          new Finding(
              group,
              f.severity(),
              f.code(),
              f.name(),
              f.cause(),
              f.message(),
              f.place(),
              null,
              null,
              f.cells()));
    }

    return out;
  }

  /// The findings of the latest receipt's check, or none when there is no receipt or no run.
  private static List<Finding> checkFindings(DemoSite site) {
    if (site.receipts().isEmpty()) {
      return List.of();
    }

    var group = label(site, Source.CHECK);
    var run = site.check(site.receipts().getFirst());
    if (run.isEmpty()) {
      return List.of();
    }

    var out = new ArrayList<Finding>();
    for (var f : run.get().findings()) {
      // A check reports a code and message; the catalog supplies the severity and name.
      Optional<CatalogEntry> entry = site.lsp().catalog(f.code());
      var severity = entry.map(CatalogEntry::severity).orElse(ERROR);
      var name = entry.map(CatalogEntry::name).orElse("");
      var place = f.path() == null ? run.get().receipt() : f.path();
      out.add(new Finding(group, severity, f.code(), name, f.cause(), f.message(), place, null));
    }

    return out;
  }

  private static boolean holdsText(Finding finding, String lowerCaseNeedle) {
    return finding.code().toLowerCase(Locale.ROOT).contains(lowerCaseNeedle)
        || finding.name().toLowerCase(Locale.ROOT).contains(lowerCaseNeedle)
        || finding.message().toLowerCase(Locale.ROOT).contains(lowerCaseNeedle);
  }

  /// Notes where a group's findings come from. A group of diagnostics is titled by its file, a
  /// recorded plan's by "Recorded plan", and anything else is a check.
  ///
  /// A file the server has no version for, as when it has not read the file, is named without one.
  static String groupNote(String title, List<Finding> members, Map<String, Integer> versions) {
    var count = members.size();
    if (members.getFirst().diagnostic() != null) {
      return count + " · " + baseName(title);
    }
    if (title.equals("Command result")) return count + " · saved command result";
    if (title.equals("Saved plan")) {
      return count + " · saved plan result";
    }

    return count + " · ae check";
  }

  /// A JSON string literal for `text`.
  ///
  /// Escapes only what JSON requires: the quote, the backslash and the control characters below
  /// U+0020, the last as four-digit Unicode escapes. A multi-line message stays one valid line of
  /// JSON.
  private static String quote(String text) {
    var out = new StringBuilder(text.length() + 2).append('"');
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      if (c == '"' || c == '\\') {
        out.append('\\').append(c);
      } else if (c < 0x20) {
        out.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
      } else {
        out.append(c);
      }
    }

    return out.append('"').toString();
  }
}
