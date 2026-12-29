package org.assemblyengine.studio.demo;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Pattern;
import org.assemblyengine.studio.contracts.FindingCells;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.jspecify.annotations.Nullable;

/// A stand-in for the live language service, `ae serve`, that answers from recorded replies.
///
/// A site's replies live under `demo/lsp/<site>/`: `registry.json` for the kinds and components,
/// `elements.json` for `ae/elements`, `cells/<element>.json` for `ae/elementCells`, and one file
/// per [State] under `states/`. The finding catalog is shared by every site at
/// `demo/lsp/catalog.json`. The demo menu switches between the state files with [#setState].
///
/// Completion is the one answer that is computed instead of recorded. It reads the text around the
/// caret, which the real server does with its tolerant parse. That reading lives here, in the
/// stand-in, and nowhere in Studio's own code.
///
/// Until [#setState] is called the server is ready. A state's reply may leave out what the state
/// does not change (a stopped server sends no new findings, for example), and the ready reply then
/// answers instead, which is how the demo shows "last known" results.
public final class DemoLanguageServer implements LanguageServer {
  private static final Pattern HEADER = Pattern.compile("^([a-z][a-z0-9_]*)\\s+([a-z][a-z0-9_]*)");
  private static final Pattern MEMBER = Pattern.compile("^\\s+([a-z][a-z0-9_]*)\\s*=");

  /// The state word of a [Reload] whose new version has not finished loading.
  private static final String LOADING = "loading";

  private static final Completions NO_COMPLETIONS = new Completions(List.of(), null);

  private static final String LOCK_PREFIX = "sha256:";
  private static final int LOCK_SHOWN_LENGTH = 8;

  private final Path dir;
  private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
  private final Map<String, @Nullable Object> registry;
  private final Map<String, @Nullable Object> catalog;
  private final Map<String, @Nullable Object> elementsReply;
  private final Map<String, @Nullable Object> ready;
  private State state = State.READY;
  private Map<String, @Nullable Object> reply;

  /// Opens the recorded replies of one site.
  ///
  /// @param dir the site's directory under `demo/lsp`; the shared catalog is read from its parent
  public DemoLanguageServer(Path dir) {
    this.dir = dir;
    registry = load("registry.json");
    var shared = Objects.requireNonNull(dir.getParent()).resolve("catalog.json");
    catalog = object(object(Json.read(shared)).get("findings"));
    elementsReply = load("elements.json");
    ready = load("states/ready.json");
    reply = ready;
  }

  /// Switches the stand-in to another recorded state, as the demo menu does, and tells the
  /// listeners.
  public void setState(State next) {
    state = next;
    reply = load("states/" + next.name().toLowerCase(Locale.ROOT) + ".json");
    listeners.forEach(Runnable::run);
  }

  @Override
  public State state() {
    return state;
  }

  @Override
  public Runnable onChange(Runnable listener) {
    listeners.add(listener);
    return () -> listeners.remove(listener);
  }

  @Override
  public List<Diagnostic> diagnostics() {
    return reported().stream().filter(diagnostic -> !diagnostic.outcome()).toList();
  }

  @Override
  public List<Diagnostic> outcomes() {
    return reported().stream().filter(Diagnostic::outcome).toList();
  }

  private List<Diagnostic> reported() {
    var diagnostics = new ArrayList<Diagnostic>();

    for (var fileJson : array(replyWith("files").get("files"))) {
      var file = object(fileJson);
      var uri = text(file.get("uri"));
      for (var diagnosticJson : array(file.get("diagnostics"))) {
        diagnostics.add(diagnostic(uri, object(diagnosticJson)));
      }
    }
    return diagnostics;
  }

  @Override
  public List<PlanFinding> planFindings() {
    var findings = new ArrayList<PlanFinding>();

    for (var findingJson : array(latestPlan().getOrDefault("findings", List.of()))) {
      var finding = object(findingJson);
      findings.add(
          new PlanFinding(
              text(finding.get("code")),
              text(finding.get("name")),
              text(finding.get("cause")),
              text(finding.get("severity")),
              text(finding.get("message")),
              text(finding.get("place")),
              FindingCells.parse(finding.get("cells"), finding.get("cells_omitted"))));
    }
    return findings;
  }

  @Override
  public boolean planStale() {
    return Boolean.TRUE.equals(latestPlan().get("stale"));
  }

  @Override
  public Optional<String> buffer(Path file) {
    if (!reply.containsKey("buffers")) {
      return Optional.empty();
    }
    return Optional.ofNullable((String) object(reply.get("buffers")).get(file.toString()));
  }

  @Override
  public List<Element> elements() {
    var elements = new ArrayList<Element>();

    for (var elementJson : array(elementsReply.get("elements"))) {
      var element = object(elementJson);
      var range = object(element.get("range"));
      var start = object(range.get("start"));
      var end = object(range.get("end"));
      elements.add(
          new Element(
              text(element.get("name")),
              text(element.get("kind")),
              text(element.get("component")),
              text(element.get("path")),
              num(start.get("line")),
              num(end.get("line")),
              box(element.get("box")),
              num(start.getOrDefault("character", 0L)),
              num(end.getOrDefault("character", (long) Integer.MAX_VALUE)),
              taken(element.get("taken"))));
    }
    return elements;
  }

  private static List<LanguageServer.Taken> taken(@Nullable Object json) {
    if (json == null) return List.of();
    var rows = new ArrayList<LanguageServer.Taken>();
    for (var row : array(json)) {
      var entry = object(row);
      rows.add(new LanguageServer.Taken(text(entry.get("by")), num(entry.get("cells"))));
    }
    return rows;
  }

  @Override
  public Optional<ElementCells> elementCells(String element) {
    var file = dir.resolve("cells").resolve(element + ".json");
    if (state == State.STOPPED || !Files.isRegularFile(file)) {
      return Optional.empty();
    }

    var cells = object(Json.read(file));
    var runs = new ArrayList<Run>();
    for (var runJson : array(cells.get("runs"))) {
      var run = object(runJson);
      runs.add(
          new Run(
              num(run.get("y")),
              num(run.get("z")),
              num(run.get("x")),
              num(run.get("length")),
              text(run.get("role")),
              (String) run.get("block"),
              (String) run.get("takenBy")));
    }
    return Optional.of(
        new ElementCells(element, versions(cells.get("versions")), List.copyOf(runs)));
  }

  @Override
  public boolean elementsStale() {
    return Boolean.TRUE.equals(reply.get("elementsStale"));
  }

  @Override
  public Map<String, Integer> elementVersions() {
    return versions(elementsReply.get("versions"));
  }

  /// The element versions, overlaid with the version of each file the active state's reply lists.
  @Override
  public Map<String, Integer> fileVersions() {
    var versions = new LinkedHashMap<>(elementVersions());

    for (var fileJson : array(replyWith("files").get("files"))) {
      var file = object(fileJson);
      versions.put(text(file.get("uri")), num(file.get("version")));
    }
    return versions;
  }

  /// Every component but the kernel, which the registry lists first.
  @Override
  public List<Component> components() {
    var components = new ArrayList<Component>();

    for (var componentJson : array(registry.get("components"))) {
      var component = object(componentJson);
      if (!"kernel".equals(component.get("kind"))) {
        components.add(
            new Component(
                text(component.get("id")),
                text(component.get("version")),
                text(component.get("kind"))));
      }
    }
    return components;
  }

  @Override
  public List<Kind> kinds() {
    var kinds = new ArrayList<Kind>();

    for (var componentJson : array(registry.get("components"))) {
      var component = object(componentJson);
      for (var kindJson : array(component.get("kinds"))) {
        kinds.add(kind(text(component.get("id")), object(kindJson)));
      }
    }
    return kinds;
  }

  @Override
  public Optional<CatalogEntry> catalog(String code) {
    if (!catalog.containsKey(code)) {
      return Optional.empty();
    }

    var entry = object(catalog.get(code));
    return Optional.of(
        new CatalogEntry(
            code,
            text(entry.get("name")),
            text(entry.get("severity")),
            text(entry.get("remedy")),
            text(entry.get("explanation")),
            text(entry.get("owner")),
            (String) entry.get("concern"),
            Boolean.TRUE.equals(entry.get("downgradable"))));
  }

  @Override
  public List<Reload> reloads() {
    if (!reply.containsKey("components")) {
      return List.of();
    }

    var reloads = new ArrayList<Reload>();
    for (var reloadJson : array(reply.get("components"))) {
      var reload = object(reloadJson);
      reloads.add(
          new Reload(
              text(reload.get("id")),
              text(reload.get("from")),
              text(reload.get("to")),
              text(reload.get("state"))));
    }
    return reloads;
  }

  /// The lock fingerprint of the reload in progress, cut short for the status bar, or an empty
  /// string when the active state's reply has none.
  public String lock() {
    var lock = (String) reply.get("lock");
    if (lock == null) {
      return "";
    }
    return lock.substring(LOCK_PREFIX.length(), LOCK_PREFIX.length() + LOCK_SHOWN_LENGTH);
  }

  @Override
  public Optional<Exit> exit() {
    if (!reply.containsKey("process")) {
      return Optional.empty();
    }

    var process = object(reply.get("process"));
    var stderr = array(process.get("stderr")).stream().map(DemoLanguageServer::text).toList();
    return Optional.of(
        new Exit(
            text(process.get("command")),
            text(process.get("cwd")),
            num(process.get("exit")),
            stderr));
  }

  /// Completes from the text before the caret. The `file` is not used, because the demo has one
  /// grammar for every file.
  ///
  /// What it offers depends on the caret's line. With no space on the line it offers the block
  /// kinds. Inside a block of a known kind it offers the members not yet set, or after an `=` the
  /// site's elements when the member names one. It offers nothing outside a block of a known kind,
  /// and a note instead of items while the kind's component is loading or the server is stopped.
  @Override
  public Completions complete(Path file, String text, int offset) {
    if (state == State.STOPPED) {
      return new Completions(
          List.of(), "The recorded engine is stopped, so completion is unavailable.");
    }

    var linesToCaret = text.substring(0, offset).split("\n", -1);
    int caretLineIndex = linesToCaret.length - 1;
    var caretLine = linesToCaret[caretLineIndex];
    if (!caretLine.contains(" ")) {
      return kindCompletions();
    }

    var header = enclosingHeader(linesToCaret);
    if (header.isEmpty()) {
      return NO_COMPLETIONS;
    }
    var kind = kinds().stream().filter(k -> k.name().equals(header.get().kind())).findFirst();
    if (kind.isEmpty()) {
      return NO_COMPLETIONS;
    }

    var reloadNote = reloadNote(kind.get());
    if (reloadNote.isPresent()) {
      return new Completions(List.of(), reloadNote.get());
    }

    int equals = caretLine.indexOf('=');
    if (equals >= 0) {
      var member = caretLine.substring(0, equals).trim();
      return elementCompletions(kind.get(), member, header.get());
    }
    return memberCompletions(kind.get(), header.get(), text, caretLineIndex);
  }

  @Override
  public void restart() {
    setState(State.READY);
  }

  /// A block's opening line: its kind and the name it gives the element.
  private record BlockHeader(int line, String kind, String name) {}

  private Completions kindCompletions() {
    var items = new ArrayList<Completion>();
    for (var kind : kinds()) {
      items.add(new Completion(kind.name(), "kind", kind.doc(), source(kind.component())));
    }
    return new Completions(items, null);
  }

  /// Finds the nearest block header at or above the caret's line, which is the last of
  /// `linesToCaret`.
  private static Optional<BlockHeader> enclosingHeader(String[] linesToCaret) {
    for (int i = linesToCaret.length - 1; i >= 0; i--) {
      var header = HEADER.matcher(linesToCaret[i]);
      if (header.find()) {
        return Optional.of(new BlockHeader(i, header.group(1), header.group(2)));
      }
    }
    return Optional.empty();
  }

  /// Explains why a kind has no members to offer yet, when its component is mid-reload.
  private Optional<String> reloadNote(Kind kind) {
    if (state != State.RELOADING) {
      return Optional.empty();
    }

    return reloads().stream()
        .filter(reload -> reload.id().equals(kind.component()) && reload.state().equals(LOADING))
        .findFirst()
        .map(reload -> {
          String replaced =
              reload.from().equals(reload.to()) ? "" : " (replacing " + reload.from() + ")";
          return "The "
              + kind.name()
              + " kind’s members appear when "
              + reload.id()
              + " "
              + reload.to()
              + " has loaded"
              + replaced
              + ".";
        });
  }

  /// Offers the site's other elements when `member` of `kind` names an element, and nothing
  /// otherwise. An element never offers itself.
  private Completions elementCompletions(Kind kind, String member, BlockHeader header) {
    boolean namesElement =
        kind.members().stream()
            .anyMatch(m -> m.name().equals(member) && m.type().equals("element"));
    if (!namesElement) {
      return NO_COMPLETIONS;
    }

    var items = new ArrayList<Completion>();
    for (var element : elements()) {
      if (!element.name().equals(header.name())) {
        items.add(
            new Completion(
                element.name(),
                element.kind(),
                "An element of this site, in " + element.path() + ".",
                source(element.component())));
      }
    }
    return new Completions(items, null);
  }

  private Completions memberCompletions(
      Kind kind, BlockHeader header, String text, int caretLineIndex) {
    var alreadySet = membersSet(text.split("\n", -1), header.line(), caretLineIndex);

    var items = new ArrayList<Completion>();
    for (var member : kind.members()) {
      if (!alreadySet.contains(member.name())) {
        items.add(
            new Completion(
                member.name(),
                member.type().replace('_', ' '),
                member.doc() + (member.required() ? "\n\nRequired." : ""),
                source(kind.component())));
      }
    }
    return new Completions(items, null);
  }

  /// The members set in the block that opens at `headerLine`, not counting the caret's line, whose
  /// member is the one being typed.
  ///
  /// The block ends at the first line that is neither blank nor indented, which is its closing
  /// brace.
  private static Set<String> membersSet(String[] lines, int headerLine, int caretLineIndex) {
    var members = new HashSet<String>();

    for (int i = headerLine + 1;
        i < lines.length && (lines[i].isEmpty() || lines[i].startsWith(" "));
        i++) {
      var member = MEMBER.matcher(lines[i]);
      if (i != caretLineIndex && member.find()) {
        members.add(member.group(1));
      }
    }
    return members;
  }

  /// The reply that answers a question about `key`: the active state's when it has one, and the
  /// ready reply's otherwise.
  private Map<String, @Nullable Object> replyWith(String key) {
    return reply.containsKey(key) ? reply : ready;
  }

  private Map<String, @Nullable Object> latestPlan() {
    var plan = replyWith("plan").get("plan");
    return plan == null ? Map.<String, @Nullable Object>of() : Json.object(plan);
  }

  /// Names where a completion comes from; the component id is the only name in this recording.
  private String source(String component) {
    if (component.equals("kernel")) {
      return "Engine";
    }
    return component;
  }

  private Map<String, @Nullable Object> load(String name) {
    return object(Json.read(dir.resolve(name)));
  }

  private static Diagnostic diagnostic(String uri, Map<String, @Nullable Object> json) {
    var range = object(json.get("range"));
    var start = object(range.get("start"));
    var end = object(range.get("end"));
    var data = object(json.get("data"));

    return new Diagnostic(
        uri,
        num(start.get("line")),
        num(start.get("character")),
        num(end.get("character")),
        num(json.get("severity")),
        text(json.get("code")),
        (String) data.get("name"),
        (String) data.get("cause"),
        text(json.get("message")),
        FindingCells.parse(data.get("cells"), data.get("cellsOmitted")),
        "",
        "",
        (String) data.get("name"),
        !data.containsKey("line") || data.get("line") != null);
  }

  private static Kind kind(String component, Map<String, @Nullable Object> json) {
    var members = new ArrayList<Member>();
    for (var memberJson : array(json.get("members"))) {
      var member = object(memberJson);
      members.add(
          new Member(
              text(member.get("name")),
              text(member.get("type")),
              Boolean.TRUE.equals(member.get("required")),
              text(member.get("doc"))));
    }
    return new Kind(text(json.get("name")), component, text(json.get("doc")), members);
  }

  /// Reads a box given as `min` and `max` corners of `[x, y, z]`, or null when absent.
  private static @Nullable Box box(@Nullable Object json) {
    if (json == null) {
      return null;
    }

    var box = object(json);
    var min = array(box.get("min"));
    var max = array(box.get("max"));
    return new Box(
        num(min.get(0)),
        num(min.get(1)),
        num(min.get(2)),
        num(max.get(0)),
        num(max.get(1)),
        num(max.get(2)));
  }

  private static Map<String, Integer> versions(@Nullable Object json) {
    var versions = new LinkedHashMap<String, Integer>();
    object(json).forEach((path, version) -> versions.put(path, num(version)));
    return versions;
  }

  private static int num(@Nullable Object json) {
    return ((Long) Objects.requireNonNull(json)).intValue();
  }

  // The readers below are for members that a recorded reply has to give. A recording that leaves
  // one out is broken, and the read fails.

  private static Map<String, @Nullable Object> object(@Nullable Object json) {
    return Json.object(Objects.requireNonNull(json));
  }

  private static List<@Nullable Object> array(@Nullable Object json) {
    return Json.array(Objects.requireNonNull(json));
  }

  private static String text(@Nullable Object json) {
    return (String) Objects.requireNonNull(json);
  }
}
