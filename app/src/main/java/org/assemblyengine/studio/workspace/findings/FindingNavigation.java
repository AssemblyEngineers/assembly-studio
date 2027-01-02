package org.assemblyengine.studio.workspace.findings;

import java.nio.file.Path;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.assemblyengine.studio.findings.Findings;
import org.assemblyengine.studio.lsp.FindingPlace;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.workspace.editor.DiagnosticLocation;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.editor.WorkPlace;
import org.assemblyengine.studio.workspace.findings.FindingArrival.Presentation;
import org.jspecify.annotations.Nullable;

/// Jumps from a finding or a diagnostic to its place in a design file.
///
/// The file may have to be read first. A jump lands only if, once it has been read, the builder is
/// still at the [WorkPlace] they asked from, the engine still reports the finding when it reported
/// it at the time of asking, and [#close] has not been called. Otherwise the jump is dropped and
/// nothing changes: no caret, open file, message or focus. A finding the engine no longer reported
/// when asked is opened at its primary place, since its exact range may no longer fit the file.
public final class FindingNavigation {
  /// How the editor opens a finding's place: once the file is read, and only while `current` still
  /// holds, it moves there and gives its answer to `completed`.
  @FunctionalInterface
  public interface Opening {
    void open(
        Optional<DiagnosticLocation> target,
        BooleanSupplier current,
        Consumer<EditorPanel.DiagnosticNavigation> completed);
  }

  private final Opening editor;
  private final LanguageServer lsp;
  private final AllFindings findings;
  private final Supplier<WorkPlace> place;
  private final FindingArrival arrival;
  private boolean closed;

  /// @param editor how the editor opens a finding's place
  /// @param findings the listed findings, which [#jumpTo] looks a diagnostic up in
  /// @param place where the builder is working now
  /// @param arrival what a jump shows once the editor has answered it
  public FindingNavigation(
      Opening editor,
      LanguageServer lsp,
      AllFindings findings,
      Supplier<WorkPlace> place,
      FindingArrival arrival) {
    this.editor = editor;
    this.lsp = lsp;
    this.findings = findings;
    this.place = place;
    this.arrival = arrival;
  }

  /// Opens a finding on its card beside the source, or at its source when it has no diagnostic.
  public void open(Findings.Finding finding) {
    open(finding, null);
  }

  void open(Findings.Finding finding, InlineFindings.@Nullable MarkedLine origin) {
    navigate(
        DiagnosticLocation.fromFinding(finding),
        finding.diagnostic(),
        finding,
        finding.diagnostic() == null ? Presentation.SOURCE : Presentation.INLINE,
        origin);
  }

  /// Opens a finding at its source line, with no card.
  public void openSource(Findings.Finding finding) {
    navigate(
        DiagnosticLocation.fromFinding(finding),
        finding.diagnostic(),
        finding,
        Presentation.SOURCE,
        null);
  }

  /// Opens the diagnostic's file with the caret on the start of its range.
  public void goTo(LanguageServer.@Nullable Diagnostic diagnostic) {
    navigate(DiagnosticLocation.from(diagnostic), diagnostic, null, Presentation.SOURCE, null);
  }

  /// Opens the listed finding of this diagnostic as [#open] does, or its source when none is
  /// listed.
  public void jumpTo(LanguageServer.@Nullable Diagnostic diagnostic) {
    for (var finding : findings.live()) {
      if (Objects.equals(finding.diagnostic(), diagnostic)) {
        open(finding);
        return;
      }
    }
    goTo(diagnostic);
  }

  public void related(LanguageServer.Diagnostic diagnostic, FindingPlace link) {
    if (link.confirmed()
        && diagnostic.related().contains(link)
        && (link.source() != null || lsp.buffer(link.file()).isEmpty()))
      checked(
          DiagnosticLocation.from(link),
          () ->
              lsp.diagnostics().contains(diagnostic)
                  && lsp.buffer(Path.of(diagnostic.file()))
                      .map(diagnostic::matchesSource)
                      .orElse(true));
  }

  /// Recheck the origin and the evidence as the destination file finishes opening.
  public void checked(DiagnosticLocation target, BooleanSupplier current) {
    if (closed || !current.getAsBoolean()) return;
    var asked = place.get();
    editor.open(
        Optional.of(target),
        () -> !closed && asked.equals(place.get()) && current.getAsBoolean(),
        result -> arrival.arrived(result, null, Presentation.SOURCE, null));
  }

  /// Drops every jump still waiting for its file, and ignores later ones.
  public void close() {
    closed = true;
  }

  private void navigate(
      Optional<DiagnosticLocation> location,
      LanguageServer.@Nullable Diagnostic diagnostic,
      Findings.@Nullable Finding finding,
      Presentation presentation,
      InlineFindings.@Nullable MarkedLine origin) {
    if (closed) return;
    var asked = place.get();
    boolean live = diagnostic != null && lsp.diagnostics().contains(diagnostic);
    editor.open(
        diagnostic != null && !live ? location.map(DiagnosticLocation::primary) : location,
        () ->
            !closed
                && asked.equals(place.get())
                && (!live || lsp.diagnostics().contains(diagnostic)),
        result -> arrival.arrived(result, finding, presentation, origin));
  }
}
