package org.assemblyengine.studio.workspace.inspector;

import java.util.Map;
import java.util.Optional;
import org.assemblyengine.studio.lsp.LanguageServer;

/// What an edit was made against: the form selection (or [#SITE_SCOPE]), the engine connection, the
/// snapshot and the file versions.
// A repaint or another members request is not a change to the source of an edit.
record EditSource(
    long selection, long connection, Optional<String> snapshot, Map<String, Integer> versions) {
  /// The selection of an edit to the site settings, which belong to no element form.
  static final long SITE_SCOPE = -1;

  boolean current(LanguageServer lsp) {
    var state = lsp.state();
    return state != LanguageServer.State.STOPPED
        && state != LanguageServer.State.UNAVAILABLE
        && connection == lsp.connectionGeneration()
        && snapshot.equals(lsp.elementsSnapshot())
        && versions.equals(lsp.fileVersions());
  }
}
