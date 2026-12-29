package org.assemblyengine.studio.view3d;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.SolveStanding;
import org.jspecify.annotations.Nullable;

/// What the last design check says about the preview, and the reader of the design's declared
/// members.
///
/// Reading a check is kept apart from applying it: [#read] takes the language server's answer and
/// records what this class owns, and the pane then tells the slices, the selection, the empty card
/// and the readout in its own order. The declaration reader starts with the first check and ends
/// with [#close], after which a late reply draws nothing.
final class PreviewDesignCheck {
  /// What one design check said.
  ///
  /// @param bound whether the drawn design is bound to the current file versions
  /// @param hasFindings whether any design error that refuses a solve was reported, positioned or
  ///   not
  /// @param startingSlowly whether the engine is taking long to start
  /// @param elements the checked elements when the check is current, or none
  record Result(
      boolean bound,
      boolean hasFindings,
      boolean startingSlowly,
      LanguageServer.State state,
      List<LanguageServer.Element> elements) {}

  private final DeclaredGeometry.Outlines outlines;
  private @Nullable DeclaredGeometry declaredGeometry;
  private LanguageServer.@Nullable Diagnostic blockingFinding;
  private @Nullable Consumer<LanguageServer.Diagnostic> openDesignFinding;
  private boolean engineStarting;
  private boolean engineStartingSlowly;
  private boolean olderBinding;

  /// @param outlines takes the declared members' outlines as each read completes
  PreviewDesignCheck(DeclaredGeometry.Outlines outlines) {
    this.outlines = outlines;
  }

  /// Reads the current editor check. The declaration reader may answer `outlines` before this
  /// returns.
  Result read(LanguageServer lsp, Path site, List<Path> files) {
    if (declaredGeometry == null) declaredGeometry = new DeclaredGeometry(lsp, site, outlines);
    declaredGeometry.refresh(files);
    // The engine's own flag stands in only while no check has been reported yet, and for the
    // recorded demo. Once one has, a finding that is not a refused source (a pending solve, say)
    // leaves the drawn design current.
    boolean bound =
        !lsp.checkingDesign()
            && lsp.completedDesignCheck()
                .map(LanguageServer.DesignCheck::bound)
                .orElse(!lsp.elementsStale())
            && lsp.elementVersions().equals(lsp.fileVersions());
    boolean hasFindings = false;
    blockingFinding = null;
    for (var finding : lsp.diagnostics()) {
      if (!SolveStanding.refusesSolve(finding)) continue;
      hasFindings = true;
      if (!finding.positioned()) continue;
      blockingFinding = finding;
      break;
    }
    engineStartingSlowly = lsp.startingSlowly();
    var state = lsp.state();
    boolean current =
        bound && (state == LanguageServer.State.READY || state == LanguageServer.State.PAUSED);
    return new Result(
        bound, hasFindings, engineStartingSlowly, state, current ? lsp.elements() : List.of());
  }

  /// Records the engine's state and whether the drawn design is older than the files. Returns
  /// whether the engine started or stopped starting, which hides or shows the camera's numbers.
  boolean checked(LanguageServer.State state, boolean stale) {
    boolean starting = state == LanguageServer.State.RELOADING;
    boolean poseChanged = starting != engineStarting;
    engineStarting = starting;
    olderBinding = stale;
    return poseChanged;
  }

  void onOpenFinding(Consumer<LanguageServer.Diagnostic> open) {
    openDesignFinding = open;
  }

  /// Whether a positioned design error blocks the preview and something can open it.
  boolean canOpenFinding() {
    return blockingFinding != null && openDesignFinding != null;
  }

  void openFinding() {
    // A caller asks canOpenFinding first.
    Objects.requireNonNull(openDesignFinding).accept(Objects.requireNonNull(blockingFinding));
  }

  /// The file of the finding that blocks the preview, or null.
  @Nullable String blockingFile() {
    return blockingFinding == null ? null : blockingFinding.file();
  }

  boolean engineStarting() {
    return engineStarting;
  }

  boolean engineStartingSlowly() {
    return engineStartingSlowly;
  }

  /// Whether the drawn design is older than the files the last check read.
  boolean olderBinding() {
    return olderBinding;
  }

  /// Whether the declaration reader has started, which declaration picks need.
  boolean reading() {
    return declaredGeometry != null;
  }

  /// The confirmed source line of each declared element, or none before the first read.
  Map<OutlineLayer.Identity, Integer> sourceLines() {
    return declaredGeometry == null ? Map.of() : declaredGeometry.sourceLines();
  }

  void close() {
    if (declaredGeometry != null) declaredGeometry.close();
  }
}
