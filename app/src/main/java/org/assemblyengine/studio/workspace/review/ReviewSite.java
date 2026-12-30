package org.assemblyengine.studio.workspace.review;

import java.util.List;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.findings.Findings.Finding;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.jspecify.annotations.Nullable;

/// The site as Review reaches it outside the window's panes: its design files after a restore, the
/// findings now listed, and a separate check of the files Review compares.
public interface ReviewSite {
  /// Takes the files of the design after a restore, and tells everything that lists them.
  void published(DemoSite.Listing files);

  /// The findings now listed, which are the live ones.
  List<Finding> liveFindings();

  /// A separate check that never sees the builder's open buffers, or null when none can start.
  @Nullable LanguageServer openEngine(@Nullable LanguageContext context);

  /// The engine available for the acceptance check, or null when none can be used.
  default @Nullable Engine solveEngine() {
    return null;
  }
}
