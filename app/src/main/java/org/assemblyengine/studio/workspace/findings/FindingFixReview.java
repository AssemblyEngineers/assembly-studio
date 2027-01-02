package org.assemblyengine.studio.workspace.findings;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import org.assemblyengine.studio.diagnostics.StudioDiagnostics;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServer.CatalogEntry;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic;
import org.assemblyengine.studio.workspace.editor.DiagnosticLocation;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.editor.EditorPanel.FindingFixTarget;
import org.assemblyengine.studio.workspace.editor.EditorPanel.SourceRevision;
import org.assemblyengine.studio.workspace.editor.FindingFix;
import org.assemblyengine.studio.workspace.editor.FindingFix.Check;
import org.assemblyengine.studio.workspace.editor.FindingFix.SavedText;
import org.jspecify.annotations.Nullable;

/// Owns one workspace's filtered review. Call on the event thread. Publishing a row grants no edit
/// authority. Only accepting that row from the current update starts a decision.
final class FindingFixReview implements AutoCloseable {
  private static final int MAX_ROWS = 32;
  private static final Duration REVIEW_LIMIT = Duration.ofSeconds(45);
  private static final Duration DECISION_LIMIT = Duration.ofSeconds(20);
  private static final String STALE =
      "The findings or design text changed. Review the fixes again.";
  private static final String CHANGED_FIX = "The engine’s fix changed. Review it again.";
  private static final String NOT_CHECKED = "The engine couldn’t check this fix.";

  record Row(
      Diagnostic diagnostic,
      String title,
      List<FindingFix.Snippet> snippets,
      List<Diagnostic> conflicts,
      @Nullable String reason) {
    Row {
      snippets = List.copyOf(snippets);
      conflicts = List.copyOf(conflicts);
    }

    boolean applicable() {
      return reason == null;
    }

    @Nullable String conflictReason() {
      return conflicts.isEmpty()
          ? null
          : "This fix overlaps another fix. Apply only one at a time.";
    }
  }

  record Update(List<Row> rows, boolean busy, @Nullable String message) {
    Update {
      rows = List.copyOf(rows);
    }
  }

  private final LanguageServer server;
  private final EditorPanel editor;
  private final Path root;
  private final Supplier<List<Diagnostic>> filtered;
  private final Consumer<Update> listener;
  // One local read and one engine request at a time. Keep at most the replacement read queued
  // if an interrupted filesystem read has not yet returned from the operating system.
  private final ThreadPoolExecutor reads =
      new ThreadPoolExecutor(
          1,
          1,
          0,
          TimeUnit.SECONDS,
          new ArrayBlockingQueue<>(1),
          Thread.ofVirtual().name("studio-finding-fix-read").factory());
  private final Timer timer = new Timer(100, event -> tick());
  private final AtomicBoolean changePending = new AtomicBoolean();
  private final Runnable unsubscribe;
  private @Nullable Review review;
  private @Nullable Decision decision;
  private @Nullable CompletableFuture<Object> request;
  private @Nullable Future<?> read;
  private boolean closed;

  FindingFixReview(
      LanguageServer server,
      EditorPanel editor,
      Path root,
      Supplier<List<Diagnostic>> filtered,
      Consumer<Update> listener) {
    this.server = server;
    this.editor = editor;
    this.root = root.toAbsolutePath().normalize();
    this.filtered = filtered;
    this.listener = listener;
    unsubscribe = server.onChange(this::engineChanged);
  }

  /// Starts a preview for the supplied live subset in its current order. A later refresh retires
  /// the old rows and their requests, including any decision that has not reached the editor.
  void refresh() {
    if (closed) return;
    retire();
    if (!available()) {
      publish(List.of(), false, "Wait for the engine to finish checking the design.");
      return;
    }
    var scope = scope();
    if (scope.diagnostics().isEmpty()) {
      publish(List.of(), false, "No live findings match the filter.");
      return;
    }
    var next = new Review(scope, deadline(REVIEW_LIMIT));
    review = next;
    timer.start();
    publish(List.of(), true, "Checking fixes…");
    if (review == next) preview(next);
  }

  /// Accepts exactly one displayed row, including one of several overlapping alternatives. A
  /// decision consumes the review. Another decision requires another preview.
  void accept(@Nullable Row row) {
    var current = review;
    if (current == null || decision != null || row == null || !row.applicable()) return;
    var candidate = current.rows.get(row);
    if (candidate == null) return;
    if (!current(current.scope)) {
      finish(STALE);
      return;
    }
    var next = new Decision(candidate, current.scope, editor.sourceRevision());
    decision = next;
    timer.start();
    publish(List.of(), true, "Rechecking the selected fix…");
    if (decision == next) verify(next);
  }

  void clear() {
    if (!closed) finish(null);
  }

  @Override
  public void close() {
    if (closed) return;
    closed = true;
    retire();
    unsubscribe.run();
    reads.shutdownNow();
  }

  private void preview(Review run) {
    if (!current(run.scope)) {
      finish(STALE);
      return;
    }
    int limit = Math.min(MAX_ROWS, run.scope.diagnostics().size());
    while (run.prepared.size() < limit) {
      var finding = run.scope.diagnostics().get(run.prepared.size());
      var file = FindingFix.file(finding);
      var reason = exclusion(finding, file);
      if (reason != null) run.prepared.add(Prepared.excluded(finding, file, reason));
      else {
        resolve(
            run.scope,
            finding,
            // A finding without a file is excluded above.
            Objects.requireNonNull(file),
            null,
            prepared -> {
              run.prepared.add(prepared);
              preview(run);
            });
        return;
      }
    }
    var rows = run.prepared.stream().map(candidate -> row(candidate, run)).toList();
    timer.stop();
    publish(rows, false, limitMessage(run.scope.diagnostics().size() - limit));
  }

  private static @Nullable String exclusion(Diagnostic finding, @Nullable Path file) {
    if (finding.fixTitle().isBlank()) return "The engine offers no automatic fix for this finding.";
    if (file == null) return "This finding does not name an editable design file. Open its source.";
    if (!finding.positioned()
        || finding.line() < 0
        || finding.start() < 0
        || !finding.primaryRange().ordered())
      return "This finding has no usable source range. Open its source.";
    return null;
  }

  private static @Nullable String limitMessage(int remaining) {
    if (remaining == 0) return null;
    return remaining == 1
        ? "Narrow the filter to review the remaining finding."
        : "Narrow the filter to review the remaining " + remaining + " findings.";
  }

  private static Row row(Prepared candidate, Review run) {
    var conflicts =
        run.prepared.stream()
            .filter(other -> candidate != other && candidate.overlaps(other))
            .map(Prepared::diagnostic)
            .toList();
    var row =
        new Row(
            candidate.diagnostic(),
            candidate.fix() == null ? candidate.diagnostic().fixTitle() : candidate.fix().title(),
            candidate.snippets(),
            conflicts,
            candidate.reason());
    run.rows.put(row, candidate);
    return row;
  }

  private void verify(Decision selected) {
    if (!decisionCurrent(selected)) {
      finish(STALE);
      return;
    }
    var expected = selected.candidate;
    resolve(
        selected.scope,
        expected.diagnostic(),
        expected.target(),
        expected.reviewed(),
        reply -> {
          if (!decisionCurrent(selected)) finish(STALE);
          else if (!expected.offered().equals(reply.fix())
              || !expected.snippets().equals(reply.snippets()))
            finish(reply.reason() == null ? CHANGED_FIX : reply.reason());
          else if (selected.scope.check().versions().containsKey(expected.diagnostic().file()))
            apply(selected);
          else open(selected);
        });
  }

  private void open(Decision selected) {
    var source = selected.candidate;
    var start = source.snippets().getFirst().range().start();
    var target =
        new DiagnosticLocation(
            source.target(),
            (int) start.line() + 1,
            (int) start.character() + 1,
            (int) start.character());
    selected.phase = Phase.OPENING;
    editor.openFindingLocation(
        Optional.of(target),
        () -> decision == selected && openingCurrent(selected),
        outcome -> opened(selected, outcome));
  }

  private boolean openingCurrent(Decision selected) {
    // The open advances navigation itself, but the builder's original tab and caret must stay
    // put until the editor selects the destination. The editor owns the navigation generation.
    return selected.selection.samePlace(editor.sourceRevision()) && transitionMatches(selected);
  }

  private void opened(Decision selected, EditorPanel.DiagnosticNavigation outcome) {
    if (decision != selected) return;
    var expected = selected.candidate;
    if (outcome != EditorPanel.DiagnosticNavigation.OPENED
        || !expected.target().equals(editor.currentFile())
        || editor
            .openDesignText(expected.target())
            .filter(expected.reviewed().text()::equals)
            .isEmpty()) {
      finish("Studio couldn’t open the reviewed design text. Review the fix again.");
      return;
    }
    selected.selection = editor.sourceRevision();
    selected.phase = Phase.SETTLING;
    tick();
  }

  private boolean transitionMatches(Decision selected) {
    if (expired(selected.deadline) || !editor.ownsFindingFixSite(server, root)) return false;
    var now = Check.capture(server);
    var before = selected.scope.check();
    return (before.equals(now) || before.opened(selected.candidate.diagnostic().file(), now))
        && selected.scope.filter().equals(filtered.get())
        && selected.scope.catalog().equals(catalog(selected.scope.diagnostics()));
  }

  private void settle(Decision selected) {
    if (!selected.selection.equals(editor.sourceRevision()) || !transitionMatches(selected)) {
      finish(STALE);
      return;
    }
    if (!available()) return;
    var next = scope();
    var previous = selected.scope;
    if (!previous.check().opened(selected.candidate.diagnostic().file(), next.check())
        || !next.filter().equals(previous.filter())
        || !next.diagnostics().equals(previous.diagnostics())
        || !next.catalog().equals(previous.catalog())) {
      finish(STALE);
      return;
    }
    selected.scope = next;
    selected.phase = Phase.VERIFYING;
    verify(selected);
  }

  private void apply(Decision selected) {
    var expected = selected.candidate;
    selected.phase = Phase.APPLYING;
    editor.applyWorkspaceEdit(
        expected.offered(),
        new FindingFixTarget(
            expected.target(),
            expected.reviewed().text(),
            expected.reviewed().disk(),
            selected.scope.check().versions().get(expected.diagnostic().file()),
            selected.selection),
        () -> decisionCurrent(selected),
        outcome -> {
          if (decision != selected) return;
          finish(
              switch (outcome) {
                case WorkspaceEditApplier.Refused refused -> refused.message();
                case WorkspaceEditApplier.Applied applied ->
                    applied.files().isEmpty()
                        ? "This fix would leave the design text unchanged."
                        : "Fix applied to the open design file.";
              });
        });
  }

  private void resolve(
      Scope scope,
      Diagnostic finding,
      Path file,
      @Nullable Source expected,
      Consumer<Prepared> done) {
    var owner = review;
    var accepting = decision;
    Integer version = scope.check().versions().get(finding.file());
    var text = editor.openDesignText(file);
    if (text.isPresent() != (version != null) || !text.equals(server.buffer(file))) {
      SwingUtilities.invokeLater(() -> {
        if (!owns(owner, accepting)) return;
        if (!current(scope)) finish(STALE);
        else
          done.accept(
              Prepared.excluded(
                  finding, file, "The engine and editor have different design text."));
      });
      return;
    }
    var pending = ask(scope.check(), finding, file);
    request = pending;
    pending.whenComplete((reply, failure) ->
        SwingUtilities.invokeLater(() -> {
          if (request != pending || !owns(owner, accepting)) return;
          request = null;
          if (!current(scope)) finish(STALE);
          else if (failure != null) done.accept(Prepared.excluded(finding, file, NOT_CHECKED));
          else read(scope, finding, file, text.orElse(null), expected, reply, done);
        }));
  }

  private boolean owns(@Nullable Review owner, @Nullable Decision accepting) {
    return review == owner && decision == accepting;
  }

  private CompletableFuture<Object> ask(Check check, Diagnostic finding, Path file) {
    try {
      return server.request(
          "textDocument/codeAction", FindingFix.request(root, file, finding), check.connection());
    } catch (RuntimeException failure) {
      return CompletableFuture.failedFuture(failure);
    }
  }

  private void read(
      Scope scope,
      Diagnostic finding,
      Path file,
      @Nullable String buffer,
      @Nullable Source expected,
      Object reply,
      Consumer<Prepared> done) {
    var owner = review;
    var accepting = decision;
    read =
        reads.submit(() -> {
          var result = attempt(finding, file, buffer, expected, reply);
          if (Thread.currentThread().isInterrupted()) return;
          SwingUtilities.invokeLater(() -> {
            if (!owns(owner, accepting)) return;
            read = null;
            if (current(scope)) done.accept(result);
            else finish(STALE);
          });
        });
  }

  // The read's future would keep what is thrown, and the review would sit out its time limit.
  private Prepared attempt(
      Diagnostic finding,
      Path file,
      @Nullable String buffer,
      @Nullable Source expected,
      Object reply) {
    try {
      return prepare(finding, file, buffer, expected, reply);
    } catch (RuntimeException | Error failure) {
      StudioDiagnostics.warn("finding fix not read error=" + failure.getClass().getSimpleName());
      return Prepared.excluded(finding, file, NOT_CHECKED);
    }
  }

  private Prepared prepare(
      Diagnostic finding,
      Path file,
      @Nullable String buffer,
      @Nullable Source expected,
      Object reply) {
    var offer = FindingFix.read(reply, finding, root, file);
    if (offer.fix() == null) return Prepared.excluded(finding, file, offer.reason());
    if (buffer != null && buffer.length() > FindingFix.MAX_SOURCE)
      return Prepared.excluded(finding, file, "This design file is too large to review here.");
    try {
      var disk = FindingFix.readSaved(root, file);
      var source = new Source(disk, buffer == null ? disk.text() : buffer);
      if (expected != null && !expected.matches(source))
        return Prepared.excluded(finding, file, STALE);
      return new Prepared(
          finding, file, offer.fix(), source, offer.fix().snippets(source.text()), null);
    } catch (IOException unreadable) {
      return Prepared.excluded(
          finding, file, "Studio couldn’t safely read the finding’s design file.");
    } catch (IllegalArgumentException refused) {
      // A refusal without a message must still leave the fix unavailable.
      return Prepared.excluded(
          finding, file, Objects.requireNonNullElse(refused.getMessage(), NOT_CHECKED));
    }
  }

  private void tick() {
    var selected = decision;
    if (selected != null) tick(selected);
    else if (review != null && !current(review.scope)) finish(STALE);
    else if (review != null && review.rows.isEmpty() && expired(review.deadline))
      finish("Checking these fixes took too long. Narrow the filter and try again.");
  }

  private void engineChanged() {
    if (!changePending.compareAndSet(false, true)) return;
    SwingUtilities.invokeLater(() -> {
      changePending.set(false);
      if (review != null) tick();
    });
  }

  private void tick(Decision selected) {
    if (selected.phase == Phase.APPLYING) return;
    if (expired(selected.deadline)) finish("Rechecking the fix took too long. Review it again.");
    else if (selected.phase == Phase.SETTLING) settle(selected);
    else if (selected.phase == Phase.OPENING && !openingCurrent(selected)) finish(STALE);
    else if (selected.phase == Phase.VERIFYING && !decisionCurrent(selected)) finish(STALE);
  }

  private boolean decisionCurrent(Decision selected) {
    return decision == selected
        && !expired(selected.deadline)
        && current(selected.scope)
        && selected.selection.equals(editor.sourceRevision());
  }

  private boolean available() {
    var state = server.state();
    return editor.ownsFindingFixSite(server, root)
        && (state == LanguageServer.State.READY || state == LanguageServer.State.PAUSED)
        && !server.checkingDesign()
        && !server.holdingBackErrors()
        && server.checkedWithChosenInputs()
        && server.checkStop().isEmpty();
  }

  private boolean current(Scope expected) {
    if (!available() || !expected.check().equals(Check.capture(server))) return false;
    var filter = filtered.get();
    if (!expected.filter().equals(filter)) return false;
    var live = server.diagnostics();
    return (expected.live() == live || expected.diagnostics().equals(liveSubset(filter, live)))
        && expected.catalog().equals(catalog(expected.diagnostics()));
  }

  private Scope scope() {
    var check = Check.capture(server);
    var filter = List.copyOf(filtered.get());
    var live = server.diagnostics();
    var diagnostics = liveSubset(filter, live);
    return new Scope(check, filter, live, diagnostics, catalog(diagnostics));
  }

  private static List<Diagnostic> liveSubset(List<Diagnostic> filter, List<Diagnostic> live) {
    var wanted = new HashSet<>(filter);
    var files = new HashSet<String>();
    for (var diagnostic : filter) files.add(diagnostic.file());
    var matched = new HashSet<Diagnostic>();
    for (var diagnostic : live)
      if (files.contains(diagnostic.file()) && wanted.contains(diagnostic)) matched.add(diagnostic);
    return filter.stream().filter(matched::remove).toList();
  }

  private Map<String, Optional<CatalogEntry>> catalog(List<Diagnostic> diagnostics) {
    var entries = new LinkedHashMap<String, Optional<CatalogEntry>>();
    for (var diagnostic : diagnostics.subList(0, Math.min(MAX_ROWS, diagnostics.size()))) {
      if (diagnostic.code() != null) entries.computeIfAbsent(diagnostic.code(), server::catalog);
    }
    return Map.copyOf(entries);
  }

  private void finish(@Nullable String message) {
    retire();
    publish(List.of(), false, message);
  }

  private void retire() {
    timer.stop();
    review = null;
    decision = null;
    if (request != null) request.cancel(false);
    request = null;
    if (read != null) {
      read.cancel(true);
      reads.purge();
    }
    read = null;
  }

  private void publish(List<Row> rows, boolean busy, @Nullable String message) {
    listener.accept(new Update(rows, busy, message));
  }

  private static long deadline(Duration limit) {
    return System.nanoTime() + limit.toNanos();
  }

  private static boolean expired(long deadline) {
    return System.nanoTime() - deadline >= 0;
  }

  private record Scope(
      Check check,
      List<Diagnostic> filter,
      List<Diagnostic> live,
      List<Diagnostic> diagnostics,
      Map<String, Optional<CatalogEntry>> catalog) {}

  private record Source(SavedText disk, String text) {
    boolean matches(Source next) throws IOException {
      return text.equals(next.text) && disk.matches(next.disk);
    }
  }

  private record Prepared(
      Diagnostic diagnostic,
      @Nullable Path file,
      @Nullable FindingFix fix,
      @Nullable Source source,
      List<FindingFix.Snippet> snippets,
      @Nullable String reason) {
    static Prepared excluded(Diagnostic finding, @Nullable Path file, @Nullable String reason) {
      return new Prepared(finding, file, null, null, List.of(), reason);
    }

    // Only a candidate with no reason against it reaches a decision, and it has all three.
    Path target() {
      return Objects.requireNonNull(file);
    }

    FindingFix offered() {
      return Objects.requireNonNull(fix);
    }

    Source reviewed() {
      return Objects.requireNonNull(source);
    }

    boolean overlaps(Prepared other) {
      return fix != null
          && other.fix != null
          && Objects.equals(file, other.file)
          && fix.overlaps(other.fix);
    }
  }

  private static final class Review {
    private final Scope scope;
    private final long deadline;
    private final List<Prepared> prepared = new ArrayList<>();
    private final Map<Row, Prepared> rows = new IdentityHashMap<>();

    Review(Scope scope, long deadline) {
      this.scope = scope;
      this.deadline = deadline;
    }
  }

  private enum Phase {
    VERIFYING,
    OPENING,
    SETTLING,
    APPLYING
  }

  private static final class Decision {
    private final Prepared candidate;
    private final long deadline = deadline(DECISION_LIMIT);
    private Scope scope;
    private SourceRevision selection;
    private Phase phase = Phase.VERIFYING;

    Decision(Prepared candidate, Scope scope, SourceRevision selection) {
      this.candidate = candidate;
      this.scope = scope;
      this.selection = selection;
    }
  }
}
