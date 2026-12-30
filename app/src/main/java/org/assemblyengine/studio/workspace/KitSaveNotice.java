package org.assemblyengine.studio.workspace;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.lsp.DesignState;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.SolveStanding;
import org.assemblyengine.studio.ui.StatusBar;
import org.assemblyengine.studio.workspace.inspector.ElementKits;
import org.jspecify.annotations.Nullable;

/// Says once in the status bar that a kit save left more elements to solve, and names the kit.
///
/// [KitSaveComparison] says which elements a save left stale, and the member replies whether any of
/// them uses the kit. The number is the engine's count when the message appears.
///
/// The event thread calls every method.
final class KitSaveNotice {
  static final String SOLVE = "solve.out-of-date";

  private final LanguageServer lsp;
  private final ElementKits kits;
  private final StatusBar status;
  private final BooleanSupplier unsavedKit;
  private final Runnable solveAll;
  private final KitSaveComparison saves = new KitSaveComparison();

  // The message shown, the count in it and the connection that counted it.
  private @Nullable String shown;
  private int shownCount;
  private long shownOn;

  /// @param unsavedKit whether any open kit holds changes its file does not
  /// @param solveAll what the message's action runs
  KitSaveNotice(
      LanguageServer lsp,
      ElementKits kits,
      StatusBar status,
      BooleanSupplier unsavedKit,
      Runnable solveAll) {
    this.lsp = lsp;
    this.kits = kits;
    this.status = status;
    this.unsavedKit = unsavedKit;
    this.solveAll = solveAll;
  }

  /// A kit's text reached its file. Call before the engine hears of the save, so that no answer
  /// arriving with that report counts as one from before it.
  void saved(Path kit) {
    var state = lsp.state();
    boolean running = state == LanguageServer.State.READY || state == LanguageServer.State.PAUSED;
    saves.saved(kit, running, lsp.answeredCompile());
  }

  void languageChanged() {
    long connection = lsp.connectionGeneration();
    if (connection != shownOn) withdraw();
    var compile = lsp.answeredCompile();
    if (compile.isEmpty()) return;
    if (shown != null && count() < shownCount) withdraw();
    var answer =
        new KitSaveComparison.Answer(
            connection,
            compile.getAsLong(),
            lsp.diagnostics().stream().anyMatch(SolveStanding::refusesSolve),
            unsavedKit.getAsBoolean(),
            stale());
    saves.answered(answer).ifPresent(this::ask);
  }

  private int count() {
    return DesignState.site(lsp, false).needSolve();
  }

  private Set<String> stale() {
    return lsp.diagnostics().stream()
        .filter(finding -> SolveStanding.of(finding) == SolveStanding.STALE)
        .map(LanguageServer.Diagnostic::namedPart)
        .filter(Objects::nonNull)
        .collect(Collectors.toUnmodifiableSet());
  }

  /// Asks which of the newly stale elements use the saved kit.
  private void ask(KitSaveComparison.Settled settled) {
    Path file;
    try {
      file = settled.kit().toRealPath();
    } catch (IOException gone) {
      return;
    }
    var made =
        lsp.elements().stream().filter(element -> settled.made().contains(element.name())).toList();
    kits.of(made)
        .thenAccept(
            used -> SwingUtilities.invokeLater(() -> say(settled, users(made, used, file))));
  }

  private static Set<String> users(
      List<LanguageServer.Element> elements, List<Set<Path>> used, Path file) {
    var users = new HashSet<String>();
    for (int i = 0; i < elements.size(); i++)
      if (used.get(i).contains(file)) users.add(elements.get(i).name());
    return users;
  }

  private void say(KitSaveComparison.Settled settled, Set<String> users) {
    // A later save speaks for itself, and an element solved since waits no more.
    if (!saves.latest(settled) || Collections.disjoint(users, stale())) return;
    saves.told(users);
    shownCount = count();
    shownOn = lsp.connectionGeneration();
    shown = "Saved " + settled.kit().getFileName() + " · " + DesignState.solveWords(shownCount);
    status.message(shown, SOLVE, "Solve all", solveAll);
  }

  private void withdraw() {
    status.clearMessage(shown);
    shown = null;
  }
}
