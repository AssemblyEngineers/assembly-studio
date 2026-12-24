package org.assemblyengine.studio.workspace;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Set;
import java.util.function.BooleanSupplier;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.lsp.DesignState;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.ui.StatusBar;
import org.assemblyengine.studio.workspace.inspector.ElementKits;
import org.assemblyengine.studio.workspace.site.PendingSolves;

/// Says once in the status bar that a kit save left more elements to solve, and names the kit.
///
/// The engine counts the elements. It compiles painting before it is saved, so what a kit makes
/// stale is already pending when the save happens. The count to compare with is therefore the last
/// one answered while no kit held unsaved changes.
///
/// The event thread calls every method.
final class KitSaveNotice {
  static final String SOLVE = "solve.out-of-date";

  /// What one complete answer of the engine said.
  ///
  /// @param solves the elements whose findings say they need a solve
  private record Answer(long connection, long compile, int count, Set<String> solves) {}

  private final LanguageServer lsp;
  private final ElementKits kits;
  private final StatusBar status;
  private final BooleanSupplier unsavedKit;
  private final Runnable solveStale;

  private Answer before;
  // The kit saved and not yet answered for, and the compile answered for when it was saved.
  private Path saved;
  private long savedAt;
  // The kit of the latest save, which alone may be named.
  private Path latest;
  private String shown;
  private int shownCount;

  /// @param unsavedKit whether any open kit holds changes its file does not
  /// @param solveStale what the message's action runs
  KitSaveNotice(
      LanguageServer lsp,
      ElementKits kits,
      StatusBar status,
      BooleanSupplier unsavedKit,
      Runnable solveStale) {
    this.lsp = lsp;
    this.kits = kits;
    this.status = status;
    this.unsavedKit = unsavedKit;
    this.solveStale = solveStale;
  }

  /// A kit's text reached its file. Call before the engine hears of the save, so that no answer
  /// arriving with that report counts as the one to compare with.
  void saved(Path kit) {
    latest = kit;
    saved = null;
    var state = lsp.state();
    boolean running = state == LanguageServer.State.READY || state == LanguageServer.State.PAUSED;
    if (!running || before == null || before.connection() != lsp.connectionGeneration()) return;
    saved = kit;
    savedAt = lsp.answeredCompile().orElse(before.compile());
  }

  void languageChanged() {
    long connection = lsp.connectionGeneration();
    if (before != null && before.connection() != connection) {
      // Another connection numbers its compiles afresh and may count from other inputs.
      before = null;
      saved = null;
      latest = null;
      withdraw();
    }
    var compile = lsp.answeredCompile();
    if (compile.isEmpty()) return;
    int count = count();
    if (shown != null && count < shownCount) withdraw();
    if (unsavedKit.getAsBoolean()) return;
    var now =
        new Answer(
            connection,
            compile.getAsLong(),
            count,
            Set.copyOf(new PendingSolves(lsp).blockingPlan()));
    if (saved != null) {
      if (now.count() > before.count()) name(saved, before, now);
      // Still the answer from before the save, which may not have counted the saved text yet.
      else if (now.compile() <= savedAt) return;
      saved = null;
    }
    before = now;
  }

  private int count() {
    return DesignState.site(lsp, false).needSolve();
  }

  /// Names the kit only when an element that uses it is among the newly pending ones.
  private void name(Path kit, Answer was, Answer now) {
    var added =
        lsp.elements().stream()
            .filter(element -> now.solves().contains(element.name()))
            .filter(element -> !was.solves().contains(element.name()))
            .toList();
    Path file;
    try {
      file = kit.toRealPath();
    } catch (IOException gone) {
      return;
    }
    kits.of(added)
        .thenAccept(used ->
            SwingUtilities.invokeLater(() -> {
              if (!kit.equals(latest) || count() < now.count()) return;
              if (used.stream().noneMatch(files -> files.contains(file))) return;
              shown = "Saved " + kit.getFileName() + " · " + DesignState.solveWords(now.count());
              shownCount = now.count();
              status.message(shown, SOLVE, "Solve stale", solveStale);
            }));
  }

  private void withdraw() {
    status.clearMessage(shown);
    shown = null;
  }
}
