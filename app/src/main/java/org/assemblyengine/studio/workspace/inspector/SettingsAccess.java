package org.assemblyengine.studio.workspace.inspector;

import java.nio.file.Path;
import java.util.Objects;
import org.assemblyengine.studio.contracts.DesignFiles;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic;
import org.assemblyengine.studio.lsp.SolveStanding;
import org.assemblyengine.studio.serve.Retained;
import org.assemblyengine.studio.workspace.editor.DiagnosticLocation;
import org.assemblyengine.studio.workspace.inspector.ElementInspector.MemberSelection;
import org.jspecify.annotations.Nullable;

/// Whether settings read from the engine can be edited now, and the sentence that says why not.
///
/// The element settings and the site settings ask the same questions of the same language server:
/// is the file in a locked library, and was the reply bound from text the editor has since changed.
final class SettingsAccess {
  static final String OUTDATED_SETTINGS =
      "These settings can’t be edited until the design errors are fixed.";

  private final LanguageServer lsp;

  SettingsAccess(LanguageServer lsp) {
    this.lsp = lsp;
  }

  /// Whether a reply comes from text other than what the editor last sent. The engine marks every
  /// reply stale while the design has findings, even when its binding is of the current text, and
  /// settings bound from the current text stay editable so a finding can be fixed from here.
  boolean outdated(Retained retained) {
    return retained.stale() && !retained.versions().equals(lsp.fileVersions());
  }

  /// The first error in a file the reply was not bound from, which the builder fixes before these
  /// settings can be edited, or null.
  @Nullable Diagnostic blockingFinding(Retained retained) {
    var versions = lsp.fileVersions();
    return lsp.diagnostics().stream()
        .filter(Diagnostic::error)
        .filter(finding -> !SolveStanding.of(finding).needed())
        .filter(finding -> !SolveStanding.inKit(finding))
        .filter(finding ->
            !Objects.equals(retained.versions().get(finding.file()), versions.get(finding.file())))
        .filter(finding -> DiagnosticLocation.from(finding).isPresent())
        .findFirst()
        .orElse(null);
  }

  String readOnlyReason(@Nullable Diagnostic blocking) {
    return blocking != null
        ? OUTDATED_SETTINGS
        : "These settings are from an earlier version of the design and can’t be edited yet.";
  }

  /// Why an element's retained settings cannot be edited, or null when they can.
  @Nullable String readOnly(MemberSelection selected) {
    var path = selected.target().path();
    if (locked(path)) return lockedReason(path);
    var retained = selected.members().retained();
    return outdated(retained) ? readOnlyReason(blockingFinding(retained)) : null;
  }

  static boolean locked(String path) {
    return DesignFiles.inLibraryStore(Path.of(path.replace('\\', '/')));
  }

  static String lockedReason(String path) {
    return DesignNames.fileName(path) + " is in a locked library and can’t be edited here.";
  }
}
