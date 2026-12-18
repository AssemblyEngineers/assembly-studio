package org.assemblyengine.studio.workspace.inspector;

import java.util.Map;
import java.util.Optional;
import org.assemblyengine.studio.lsp.LanguageServer;

/// The language server's state when the Inspector read it. A change to any part is a new read.
record ReadState(
    LanguageServer.State state,
    boolean trusted,
    long connection,
    long revision,
    long designCheckRevision,
    boolean checking,
    Optional<String> snapshot,
    Map<String, Integer> versions) {
  static ReadState capture(LanguageServer lsp, boolean trusted) {
    return new ReadState(
        lsp.state(),
        trusted,
        lsp.connectionGeneration(),
        lsp.elementsRevision(),
        lsp.designCheckRevision(),
        lsp.checkingDesign(),
        lsp.elementsSnapshot(),
        lsp.fileVersions());
  }

  EditSource siteSource() {
    return new EditSource(EditSource.SITE_SCOPE, connection, snapshot, versions);
  }

  EditSource elementSource(long session) {
    return new EditSource(session, connection, snapshot, versions);
  }
}
