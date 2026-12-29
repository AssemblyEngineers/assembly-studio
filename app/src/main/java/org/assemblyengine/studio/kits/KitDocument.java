package org.assemblyengine.studio.kits;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import org.assemblyengine.studio.diagnostics.StudioDiagnostics;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.UnreadReply;
import org.jspecify.annotations.Nullable;

/// The grid's side of a `.aekit` file that has an editor tab. The tab's text is the one document of
/// the kit. This keeps no copy of it: it has the engine read the text each time it changes, and
/// writes each stroke back into it as one step of its history.
///
/// A stroke shows at once and reaches the text when the engine answers `ae/workspace/paint`.
/// Strokes are asked about one at a time, in the order painted. What is asked for meanwhile and
/// needs them in the text, such as a save or an undo, waits its turn behind them. An answer for a
/// text that has changed since is dropped and the stroke is asked about again on the new text. When
/// the new text no longer holds the cells the stroke was painted on, when the engine refuses it or
/// when no answer comes, the stroke is given up with everything waiting behind it, and the grid
/// shows the text.
///
/// Used on the event thread.
public final class KitDocument implements AutoCloseable {
  /// The editor tab, as the grid needs it. Calls are made on the event thread.
  public interface Text {
    String text();

    /// Why the text takes no edit now, or null when it does.
    @Nullable String locked();

    /// Makes the edits of a stroke, which are in ascending order and do not overlap, as one step of
    /// the text's history.
    void paint(List<KitPainting.Edit> edits);

    /// Makes the edits of any other change, in ascending order and not overlapping, as one step of
    /// the history called `step`.
    default void change(String step, List<KitPainting.Edit> edits) {
      paint(edits);
    }

    /// Whether the text holds edits not yet saved.
    default boolean dirty() {
      return false;
    }

    default boolean saving() {
      return false;
    }

    /// What became of the file outside Studio while the text kept its own version, or null.
    default @Nullable String notice() {
      return null;
    }
  }

  /// What one press or drag painted, on one section of the size it had then.
  ///
  /// @param cells by their index, row by row from the top left
  public record Stroke(String section, int width, int height, Map<Integer, Change> cells) {
    public Stroke {
      cells = Map.copyOf(cells);
    }

    /// `kit` with this stroke on it, or null when it no longer has what the stroke was painted on.
    @Nullable Kit over(Kit kit) {
      var sections = new ArrayList<>(kit.sections());
      for (int at = 0; at < sections.size(); at++) {
        var each = sections.get(at);
        if (!each.name().equals(section)) continue;
        if (each.width() != width || each.height() != height) return null;
        var painted = new ArrayList<>(each.cells());
        for (var cell : cells.entrySet()) {
          var change = cell.getValue();
          if (!painted.get(cell.getKey()).equals(change.from())) return null;
          if (!change.to().isEmpty()
              && kit.fills().stream().noneMatch(fill -> fill.id().equals(change.to()))) return null;
          painted.set(cell.getKey(), change.to());
        }
        sections.set(at, new Kit.Section(section, width, height, each.bay(), painted));
        return new Kit(kit.fills(), sections);
      }
      return null;
    }
  }

  /// A cell's paint before and after, each the empty string for none.
  public record Change(String from, String to) {}

  /// The one block of the text a change may touch: the block of `type` called `before`, which the
  /// changed text calls `after`. A null name is for the block a change adds or removes.
  public record Subject(String type, @Nullable String before, @Nullable String after) {}

  /// A change to the kit other than painting, planned on the text as it is.
  ///
  /// @param edits the edits of that text, in ascending order and not overlapping
  /// @param meant whether what the engine reads in the changed text is what the change meant
  /// @param subject the block it changes. The text of every other block stays.
  /// @param refusal why there is no such change, and then the others are null
  public record Rewrite(
      @Nullable List<KitPainting.Edit> edits,
      @Nullable Predicate<EngineKits.Grids> meant,
      @Nullable Subject subject,
      @Nullable String refusal) {
    static Rewrite of(
        List<KitPainting.Edit> edits, Predicate<EngineKits.Grids> meant, Subject subject) {
      return new Rewrite(List.copyOf(edits), meant, subject, null);
    }

    static Rewrite refused(String why) {
      return new Rewrite(null, null, null, why);
    }
  }

  private record Changing(
      String step,
      BooleanSupplier wanted,
      Function<InText, Rewrite> plan,
      CompletableFuture<Optional<String>> done) {
    void refuse(String why) {
      done.complete(Optional.of(why));
    }
  }

  private sealed interface Waiting {}

  private record Paint(Stroke stroke) implements Waiting {}

  private enum Kind {
    UNDO,
    REDO,
    OTHER
  }

  private record Step(Kind kind, Runnable run, Consumer<String> refused) implements Waiting {}

  /// How long a stroke may take to reach the text before it is given up. The engine answers these
  /// requests without compiling, so this only ends a wait on one that has hung.
  private static final int PATIENCE_MILLIS = 30_000;

  static final String NOTHING = " Nothing was painted.";
  static final String DISCARDED = "The painted cells were discarded.";
  private static final String CLOSED = "The kit’s tab was closed.";
  private static final String MOVED = "The text changed while the engine read it. Try again.";
  static final String NO_KIT = "The text doesn’t read as a kit.";
  static final String SPILLED =
      "Studio can’t make this change without altering other parts of the kit’s text.";

  private final Text text;
  private final LanguageServer engine;
  private final EngineKits kits;
  private final Consumer<String> report;
  private final Timer patience;
  private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
  private final List<Runnable> closing = new CopyOnWriteArrayList<>();
  private final ArrayDeque<Waiting> queue = new ArrayDeque<>();
  private final Runnable unsubscribe;
  // What a text last read as, and that text, or both null before the first. A failed read keeps
  // both, so a grid made meanwhile has the text that goes with its cells.
  private EngineKits.@Nullable Reading reading;
  private @Nullable String readText;
  // The text the engine last answered about, read or not, or null when one is due.
  private @Nullable String answeredText;
  // Why reading `answeredText` failed, or null when it did not.
  private @Nullable String failure;
  // Whether `failure` is Studio's own, met reading the engine's reply.
  private boolean unreadReply;
  // Why the last stroke was given up, until the next one or the next edit.
  private @Nullable String refusal;
  private long connection;
  // Numbers the requests, so only the answer to the one now awaited is taken. 0 for none.
  private long requests;
  private long asked;
  private long asking;
  // Set while a stroke is written into the text, whose changes meanwhile are not edits to read.
  private boolean writing;
  // Set while a waiting step runs, which may open a dialog and let events through.
  private boolean running;
  private boolean closed;
  private long strokes;
  // The presses and changes begun whose edits the text has yet to take or be refused.
  private int underway;
  // Whether a reading of an edited text is waiting for the edit to end.
  private boolean due;

  /// @param report told why a stroke was given up, in words for the status line
  public KitDocument(Text text, LanguageServer engine, Consumer<String> report) {
    this(text, engine, report, PATIENCE_MILLIS);
  }

  KitDocument(Text text, LanguageServer engine, Consumer<String> report, int patienceMillis) {
    this.text = Objects.requireNonNull(text);
    this.engine = Objects.requireNonNull(engine);
    this.kits = new EngineKits(engine);
    this.report = Objects.requireNonNull(report);
    patience = new Timer(patienceMillis, event -> gaveNoAnswer());
    patience.setRepeats(false);
    connection = engine.connectionGeneration();
    unsubscribe =
        engine.onChange(() -> {
          if (SwingUtilities.isEventDispatchThread()) engineChanged();
          else SwingUtilities.invokeLater(this::engineChanged);
        });
  }

  /// Runs `listener` after each change to what this shows. The text is read while anyone listens.
  ///
  /// @return removes the listener
  public Runnable onChange(Runnable listener) {
    listeners.add(Objects.requireNonNull(listener));
    read();
    return () -> listeners.remove(listener);
  }

  /// What the text last read as, with the strokes still on their way painted on it, or null before
  /// the engine has answered.
  public EngineKits.@Nullable Reading reading() {
    if (!(reading instanceof EngineKits.Grids grids)) return reading;
    var strokes = new ArrayList<Stroke>();
    var undone = new ArrayDeque<Stroke>();
    for (var each : queue) {
      if (each instanceof Paint paint) {
        strokes.add(paint.stroke());
        undone.clear();
      } else if (each instanceof Step step) {
        if (step.kind() == Kind.UNDO && !strokes.isEmpty()) undone.push(strokes.removeLast());
        else if (step.kind() == Kind.REDO && !undone.isEmpty()) strokes.add(undone.pop());
      }
    }
    var kit = grids.kit();
    for (var stroke : strokes) {
      var painted = stroke.over(kit);
      if (painted != null) kit = painted;
    }
    return new EngineKits.Grids(kit, grids.details());
  }

  /// A text and the grids it reads as.
  public record InText(String text, EngineKits.Grids grids) {}

  /// The text as it is now with the grids it holds, no stroke on its way among them, or empty while
  /// the engine has not read it as a kit.
  public Optional<InText> inText() {
    return current() && reading instanceof EngineKits.Grids grids
        // Text that is current has been read.
        ? Optional.of(new InText(Objects.requireNonNull(readText), grids))
        : Optional.empty();
  }

  /// The text that [#reading] was read from, or null before a text has been read.
  @Nullable String readText() {
    return readText;
  }

  /// Whether [#reading] is of the text as it is now.
  public boolean current() {
    return answeredText != null && failure == null && answeredText.equals(text.text());
  }

  /// Why the engine could not read the text as it is now, or null when it did or has yet to.
  public @Nullable String failure() {
    return failure != null && text.text().equals(answeredText) ? failure : null;
  }

  /// Whether [#failure] is Studio's own, met reading the engine's reply, and no fault of the
  /// engine.
  boolean unreadReply() {
    return unreadReply;
  }

  /// Why the engine can't be asked now, or null when it can.
  public @Nullable String unready() {
    return EngineKits.unready(engine.state());
  }

  /// Why the kit takes no change now, painting or other, or null when it does.
  public @Nullable String locked() {
    var unready = unready();
    return unready != null ? unready : text.locked();
  }

  /// Why the last stroke was given up, or null once another is painted or the text is edited.
  public @Nullable String refusal() {
    return refusal;
  }

  /// Whether the kit holds work not yet saved, strokes on their way included.
  public boolean unsaved() {
    return pending() || text.dirty();
  }

  public boolean saving() {
    return text.saving();
  }

  /// What became of the file outside Studio, or null. See [Text#notice].
  public @Nullable String notice() {
    return text.notice();
  }

  /// Reads again a text the engine could not read.
  public void retry() {
    failure = null;
    answeredText = null;
    read();
    changed();
  }

  /// Runs `listener` once, when the tab closes.
  public void onClose(Runnable listener) {
    closing.add(Objects.requireNonNull(listener));
  }

  /// Why no stroke can be painted now, or null when one can.
  public @Nullable String paintLocked() {
    var unready = unready();
    return unready != null ? unready + " Painting waits for it." : text.locked();
  }

  /// Whether a stroke has yet to reach the text.
  public boolean pending() {
    return queue.stream().anyMatch(each -> each instanceof Paint);
  }

  /// How many strokes this document has taken, presses and changes begun among them. A decision
  /// about its text was not made for one taken since, even before it reaches the text.
  public long strokes() {
    return strokes;
  }

  /// Counts an edit that the text holds no part of yet: a press that is still painting, or a change
  /// the engine is still reading. Closing or replacing the text meanwhile would lose it.
  ///
  /// @return ends it, to run once
  public Runnable beginEdit() {
    strokes++;
    underway++;
    return () -> underway--;
  }

  /// Whether a stroke, a press or a change has yet to reach the text.
  public boolean editing() {
    return underway > 0 || pending();
  }

  /// Paints a stroke. A cell it leaves as it was is not part of it.
  public void paint(Stroke stroke) {
    refusal = null;
    // A stroke is never dropped in silence: a grid that still draws it has to hear.
    var locked = closed ? CLOSED + NOTHING : paintLocked();
    if (locked != null) {
      giveUp(locked);
      return;
    }
    queue.add(new Paint(Objects.requireNonNull(stroke)));
    strokes++;
    if (!patience.isRunning()) patience.start();
    changed();
    pump();
  }

  /// Puts an undo or redo of the text behind the strokes on their way, so that it takes back the
  /// last of them. The grid shows the result at once.
  ///
  /// @return false when no stroke is on its way, and the caller takes the step itself
  public boolean history(boolean redo, Runnable step) {
    if (!pending()) return false;
    queue.add(new Step(redo ? Kind.REDO : Kind.UNDO, step, why -> {}));
    changed();
    return true;
  }

  /// Runs `step` once the strokes painted so far are in the text, or `refused` with why one was
  /// not.
  ///
  /// @return false when no stroke is on its way, and the caller takes the step itself
  public boolean after(Runnable step, Consumer<String> refused) {
    if (!pending()) return false;
    queue.add(new Step(Kind.OTHER, step, refused));
    return true;
  }

  /// Makes a change other than painting as one step of the text's history, called `step`. It waits
  /// for the strokes on their way, and the text takes it only once the engine reads the changed
  /// text with no finding and as `plan` meant it.
  ///
  /// @param wanted asked before the text is touched, for a builder who has called the change off
  /// @param plan the change to a text that reads as a kit
  /// @return why nothing changed, or empty once it has. It completes on the event thread.
  public CompletableFuture<Optional<String>> change(
      String step, BooleanSupplier wanted, Function<InText, Rewrite> plan) {
    var changing = new Changing(step, wanted, plan, new CompletableFuture<>());
    // A change the text would refuse at once is no edit of it.
    if (!closed && locked() == null) {
      var ended = beginEdit();
      changing.done().whenComplete((refused, failed) -> ended.run());
    }
    begin(changing);
    return changing.done();
  }

  private void begin(Changing changing) {
    if (after(() -> begin(changing), changing::refuse)) return;
    var why = closed ? CLOSED : unready() != null ? unready() : text.locked();
    if (why != null) {
      changing.refuse(why);
      return;
    }
    var now = text.text();
    kits.read(now)
        .whenComplete((reading, failed) -> {
          if (failed != null) changing.refuse(EngineKits.reason(failed));
          else if (!(reading instanceof EngineKits.Grids grids)) changing.refuse(NO_KIT);
          else if (!text.text().equals(now)) changing.refuse(MOVED);
          else plan(changing, new InText(now, grids));
        });
  }

  private void plan(Changing changing, InText before) {
    Rewrite rewrite;
    try {
      rewrite = changing.plan().apply(before);
    } catch (RuntimeException failure) {
      // Left to the future it came from, this would leave the caller waiting for ever.
      changing.done().completeExceptionally(failure);
      return;
    }
    if (rewrite.refusal() != null) {
      changing.refuse(rewrite.refusal());
      return;
    }
    // A rewrite that is no refusal holds the other three.
    var edits = Objects.requireNonNull(rewrite.edits());
    var meant = Objects.requireNonNull(rewrite.meant());
    var subject = Objects.requireNonNull(rewrite.subject());
    var after = EngineKits.edited(before.text(), edits);
    kits.read(after)
        .whenComplete((reading, failed) -> {
          if (failed != null) changing.refuse(EngineKits.reason(failed));
          else if (reading instanceof EngineKits.Findings findings)
            changing.refuse(
                "The engine doesn’t read the changed kit: "
                    + findings.findings().getFirst().message());
          else if (!(reading instanceof EngineKits.Grids grids) || !meant.test(grids))
            changing.refuse("The engine reads the changed kit differently from the change.");
          // The reading says nothing of a part or a comment, so the text is compared for those.
          else if (!KitSource.untouched(before.text(), after, subject)) changing.refuse(SPILLED);
          else take(changing, before.text(), edits, after, grids);
        });
  }

  private void take(
      Changing changing,
      String sent,
      List<KitPainting.Edit> edits,
      String after,
      EngineKits.Grids grids) {
    // A stroke painted meanwhile goes first, and the change is planned again on its text.
    if (pending()) {
      begin(changing);
      return;
    }
    var why = closed ? CLOSED : text.locked();
    if (why == null && !text.text().equals(sent)) why = MOVED;
    if (why == null && !changing.wanted().getAsBoolean()) why = "Nothing was changed.";
    if (why != null) {
      changing.refuse(why);
      return;
    }
    reading = grids;
    readText = after;
    answeredText = after;
    failure = null;
    refusal = null;
    writing = true;
    try {
      text.change(changing.step(), edits);
    } finally {
      writing = false;
    }
    read();
    changed();
    changing.done().complete(Optional.empty());
  }

  /// Gives up every stroke not yet in the text, for a builder who is dropping their edits.
  public void drop() {
    if (queue.isEmpty()) return;
    var steps = empty();
    changed();
    refuse(steps, DISCARDED);
  }

  /// The tab's text changed other than by a stroke.
  public void textChanged() {
    if (writing || closed) return;
    refusal = null;
    // One edit can be a removal and then an insertion, so the text is read once both are made.
    if (due) return;
    due = true;
    SwingUtilities.invokeLater(() -> {
      due = false;
      if (!closed && (!listeners.isEmpty() || pending())) read();
    });
  }

  /// The tab's state that the grid shows, such as being saved, changed.
  public void tabChanged() {
    if (!writing) changed();
  }

  @Override
  public void close() {
    if (closed) return;
    closed = true;
    drop();
    patience.stop();
    unsubscribe.run();
    closing.forEach(Runnable::run);
    closing.clear();
  }

  private void engineChanged() {
    if (closed) return;
    var unready = unready();
    if (unready != null) {
      asked = 0;
      if (pending()) giveUp(unready + NOTHING);
      else changed();
      return;
    }
    if (engine.connectionGeneration() != connection) {
      connection = engine.connectionGeneration();
      asked = 0;
      // What a text reads as stays, but a text this connection has not been asked about is due.
      if (failure != null) {
        failure = null;
        answeredText = null;
      }
    }
    if (!listeners.isEmpty() || pending()) read();
    changed();
  }

  private void read() {
    if (closed || asked != 0 || unready() != null) return;
    var now = text.text();
    if (now.equals(answeredText)) return;
    long ask = ++requests;
    asked = ask;
    kits.read(now).whenComplete((answer, failed) -> answered(ask, now, answer, failed));
  }

  private void answered(
      long ask, String sent, EngineKits.@Nullable Reading answer, @Nullable Throwable failed) {
    if (closed || asked != ask) return;
    asked = 0;
    answeredText = sent;
    if (failed == null) {
      // A question that didn't fail was answered.
      reading = Objects.requireNonNull(answer);
      readText = sent;
      failure = null;
    } else {
      failure = EngineKits.reason(failed);
      unreadReply = EngineKits.cause(failed) instanceof UnreadReply;
    }
    if (!text.text().equals(sent)) read();
    changed();
    pump();
  }

  /// Takes the waiting strokes and steps as far as it can without an answer.
  private void pump() {
    while (!closed && !running && asking == 0 && !queue.isEmpty()) {
      if (queue.getFirst() instanceof Step step) {
        queue.removeFirst();
        run(step);
      } else if (!send(((Paint) queue.getFirst()).stroke())) {
        return;
      }
    }
    if (queue.isEmpty()) patience.stop();
  }

  private void run(Step step) {
    running = true;
    try {
      call(step.run());
    } finally {
      running = false;
    }
    changed();
  }

  /// Asks the engine to paint the first stroke, or deals with it without asking.
  ///
  /// @return whether it was dealt with, so the next can be taken
  private boolean send(Stroke stroke) {
    var now = text.text();
    if (!now.equals(answeredText)) {
      if (unready() == null) {
        read();
        return false;
      }
      giveUp(unready() + NOTHING);
      return true;
    }
    if (failure != null) {
      giveUp(failure + NOTHING);
      return true;
    }
    if (!(reading instanceof EngineKits.Grids grids)) {
      giveUp("The text no longer reads as a kit." + NOTHING);
      return true;
    }
    var painted = stroke.over(grids.kit());
    if (painted == null) {
      giveUp("The text changed under the painted cells." + NOTHING);
      return true;
    }
    if (painted.equals(grids.kit())) {
      queue.removeFirst();
      changed();
      return true;
    }
    var locked = paintLocked();
    if (locked != null) {
      giveUp(locked);
      return true;
    }
    return ask(now, painted, new EngineKits.Grids(painted, grids.details()));
  }

  /// @return whether the stroke was dealt with, which it is when the engine can't be asked at all
  private boolean ask(String now, Kit painted, EngineKits.Grids grids) {
    long ask = ++requests;
    CompletableFuture<KitPainting.Painted> answer;
    try {
      answer = kits.paint(now, grids);
    } catch (RuntimeException | Error failure) {
      // The request is encoded here. Left awaited, it would be given up for want of an answer.
      notAsked(failure);
      return true;
    }
    asking = ask;
    answer.thenAccept(done -> landed(ask, now, painted, done));
    return false;
  }

  private void notAsked(Throwable failure) {
    StudioDiagnostics.record("kit paint not asked error=" + failure.getClass().getSimpleName());
    giveUp(
        (failure instanceof OutOfMemoryError
                ? "Studio ran out of memory asking the engine to paint."
                : "Studio couldn’t ask the engine to paint.")
            + NOTHING);
  }

  private void landed(long ask, String sent, Kit kit, KitPainting.Painted painted) {
    if (closed || asking != ask) return;
    asking = 0;
    if (!text.text().equals(sent)) {
      // Painted on a text that is gone: the answer is thrown away and the stroke asked again.
      pump();
    } else if (painted.refusal() != null) {
      giveUp(painted.refusal() + NOTHING);
    } else if (text.locked() != null) {
      giveUp(text.locked());
    } else {
      queue.removeFirst();
      // An answer that is no refusal holds the text, its edits and its details.
      var details = Objects.requireNonNull(painted.details());
      var edits = Objects.requireNonNull(painted.edits());
      reading = new EngineKits.Grids(kit, details);
      readText = painted.text();
      answeredText = readText;
      failure = null;
      writing = true;
      try {
        text.paint(edits);
      } finally {
        writing = false;
      }
      patience.restart();
      read();
      changed();
      pump();
    }
  }

  private void gaveNoAnswer() {
    if (closed || !pending()) return;
    asked = 0;
    giveUp("The engine didn’t answer." + NOTHING);
  }

  /// Ends every stroke and step waiting, says why, and leaves the grid showing the text.
  private void giveUp(String why) {
    refusal = why;
    var steps = empty();
    report.accept(why);
    changed();
    refuse(steps, why);
  }

  private static void refuse(List<Step> steps, String why) {
    steps.forEach(step -> call(() -> step.refused().accept(why)));
  }

  /// Runs what a caller left waiting. One that fails is reported as an uncaught failure, and those
  /// behind it still run.
  private static void call(Runnable callback) {
    try {
      callback.run();
    } catch (RuntimeException failure) {
      var thread = Thread.currentThread();
      thread.getUncaughtExceptionHandler().uncaughtException(thread, failure);
    }
  }

  /// Empties the queue and answers with the steps that were in it, whose callers still wait.
  private List<Step> empty() {
    var steps =
        queue.stream().filter(each -> each instanceof Step).map(each -> (Step) each).toList();
    queue.clear();
    asking = 0;
    patience.stop();
    return steps;
  }

  private void changed() {
    listeners.forEach(Runnable::run);
  }
}
