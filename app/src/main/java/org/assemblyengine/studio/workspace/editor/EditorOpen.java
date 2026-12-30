package org.assemblyengine.studio.workspace.editor;

import java.nio.file.Path;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.workspace.editor.EditorNavigation.HistoryMove;
import org.assemblyengine.studio.workspace.editor.EditorNavigation.Intent;
import org.assemblyengine.studio.workspace.editor.EditorNavigation.LoadMode;
import org.assemblyengine.studio.workspace.editor.EditorNavigation.Location;
import org.assemblyengine.studio.workspace.editor.EditorNavigation.PendingOpen;
import org.jspecify.annotations.Nullable;

/// The interaction owns its evidence, load policy and result. The editor decides when a result can
/// be committed to Swing, and a tab restoration owns its sequence independently of Swing.
final class EditorOpen {
  private EditorOpen() {}

  enum Outcome {
    OPENED,
    INVALID,
    UNAVAILABLE,
    SUPERSEDED
  }

  sealed interface Request permits Visit, Jump, History, Restore, Rename, Handover {
    Location destination();

    default LoadMode loadMode() {
      return LoadMode.CURRENT_ONLY;
    }

    default boolean originMatches() {
      return true;
    }

    default boolean originMatchesAfterOpen() {
      return originMatches();
    }

    default boolean needsAvailableEditor() {
      return false;
    }

    default void finish(Outcome outcome) {}
  }

  sealed interface Visit extends Request permits Document, Element, Behind {
    @Override
    default LoadMode loadMode() {
      return LoadMode.OPEN_IN_BACKGROUND;
    }
  }

  record Document(Location destination, Runnable completed) implements Visit {
    @Override
    public void finish(Outcome outcome) {
      if (outcome == Outcome.OPENED) completed.run();
    }
  }

  /// A tab for a surface that shows the file's text otherwise. It takes nobody to it.
  record Behind(Location destination, Runnable settled) implements Visit {
    @Override
    public void finish(Outcome outcome) {
      settled.run();
    }
  }

  record Element(Location destination, int lastLine, BooleanSupplier current) implements Visit {
    @Override
    public LoadMode loadMode() {
      return LoadMode.REVEAL_ELEMENT;
    }

    @Override
    public boolean originMatches() {
      return current.getAsBoolean();
    }
  }

  record History(HistoryMove move) implements Request {
    @Override
    public Location destination() {
      return move.location();
    }
  }

  sealed interface Jump extends Request permits DiagnosticJump, Language {
    @Nullable Location checkedDestination(String text);

    @Override
    default boolean needsAvailableEditor() {
      return true;
    }
  }

  sealed interface DiagnosticJump extends Jump permits Diagnostic, Finding {
    DiagnosticLocation target();

    @Override
    default Location destination() {
      var target = target();
      return new Location(target.file(), target.line(), target.column());
    }

    @Override
    default @Nullable Location checkedDestination(String text) {
      var location = target().resolveIn(text);
      return location == null
          ? null
          : new Location(location.file(), location.line(), location.column());
    }
  }

  /// A caller can wait for any terminal result while its editor is alive.
  record Diagnostic(DiagnosticLocation target, Consumer<Outcome> completed)
      implements DiagnosticJump {
    @Override
    public void finish(Outcome outcome) {
      completed.accept(outcome);
    }
  }

  /// The workspace callback presents a live finding. A superseded presentation has no UI result,
  /// but `settled` runs for every outcome.
  record Finding(
      DiagnosticLocation target,
      BooleanSupplier current,
      Consumer<Outcome> present,
      Runnable settled)
      implements DiagnosticJump {
    @Override
    public LoadMode loadMode() {
      return LoadMode.REPLACE_PENDING;
    }

    @Override
    public boolean originMatches() {
      return current.getAsBoolean();
    }

    @Override
    public void finish(Outcome outcome) {
      if (outcome != Outcome.SUPERSEDED) present.accept(outcome);
      settled.run();
    }
  }

  record Language(EditorLanguageActions.Jump jump) implements Jump {
    @Override
    public Location destination() {
      return jump.location().destination();
    }

    @Override
    public @Nullable Location checkedDestination(String text) {
      return jump.location().range().fits(text) ? destination() : null;
    }

    @Override
    public boolean originMatches() {
      return jump.current();
    }

    @Override
    public boolean originMatchesAfterOpen() {
      return jump.currentAfterOpen();
    }

    @Override
    public void finish(Outcome outcome) {
      if (outcome == Outcome.INVALID || outcome == Outcome.UNAVAILABLE) jump.unavailable().run();
    }
  }

  /// The rename is already waiting for this open and must settle even if navigation is superseded.
  record Rename(Location destination, BooleanSupplier current, Runnable opened, Runnable refused)
      implements Request {
    @Override
    public boolean originMatches() {
      return current.getAsBoolean();
    }

    @Override
    public boolean originMatchesAfterOpen() {
      // Registering the overlay retires the old binding. The rename owns the new check.
      return true;
    }

    @Override
    public boolean needsAvailableEditor() {
      return true;
    }

    @Override
    public void finish(Outcome outcome) {
      if (outcome == Outcome.OPENED) opened.run();
      else refused.run();
    }
  }

  /// Another surface gives its file up to the text, so it hears of every outcome and nothing is
  /// opened later.
  record Handover(Location destination, Runnable settled) implements Request {
    @Override
    public boolean needsAvailableEditor() {
      return true;
    }

    @Override
    public void finish(Outcome outcome) {
      settled.run();
    }
  }

  record Restore(Location destination, Restoration sequence) implements Request {
    @Override
    public void finish(Outcome outcome) {
      sequence.loading = null;
      if (outcome == Outcome.UNAVAILABLE) sequence.failed = this;
    }
  }

  /// Each retry belongs to one saved tab. Retrying it leaves the next saved tab and active tab
  /// unchanged, and a retry left over from another failure cannot move the sequence.
  static final class Restoration {
    private final SiteState.Tabs saved;
    private final Intent intent;
    private final Runnable done;
    private int next;
    private @Nullable PendingOpen loading;
    private @Nullable Restore failed;

    Restoration(SiteState.Tabs saved, Intent intent, Runnable done) {
      this.saved = saved;
      this.intent = intent;
      this.done = done;
    }

    Intent intent() {
      return intent;
    }

    @Nullable PendingOpen loading() {
      return loading;
    }

    void reading(PendingOpen pending) {
      loading = pending;
    }

    boolean failed() {
      return failed != null;
    }

    boolean retry(Restore request) {
      if (failed != request) return false;
      failed = null;
      return true;
    }

    boolean complete() {
      return next == saved.open().size();
    }

    Restore next() {
      var tab = saved.open().get(next++);
      return new Restore(new Location(Path.of(tab.file()), tab.line(), tab.column()), this);
    }

    Optional<Path> active() {
      return Optional.ofNullable(saved.active()).map(Path::of);
    }

    void done() {
      done.run();
    }
  }
}
