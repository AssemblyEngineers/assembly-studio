package org.assemblyengine.studio.workspace;

import java.util.List;
import java.util.function.BooleanSupplier;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.findings.Findings;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.lsp.LiveLanguageServer;
import org.assemblyengine.studio.workspace.review.ReviewSite;
import org.assemblyengine.studio.workspace.site.EngineReadiness;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.jspecify.annotations.Nullable;

/// The site as one window's Review reaches it: the design files a restore publishes to the site
/// tree and the language service, the live findings, and a separate engine for Review's checks.
/// Once the window is disposed nothing is published and no engine starts.
final class ReviewSiteAccess implements ReviewSite {
  private final DemoSite site;
  private final SiteTree tree;
  private final LanguageServer lsp;
  private final WorkspaceEngine engines;
  private final BooleanSupplier disposed;
  private final Runnable followDocuments;

  /// @param disposed whether the window has been disposed, read on the thread that asks
  ReviewSiteAccess(
      DemoSite site,
      SiteTree tree,
      LanguageServer lsp,
      WorkspaceEngine engines,
      BooleanSupplier disposed,
      Runnable followDocuments) {
    this.site = site;
    this.tree = tree;
    this.lsp = lsp;
    this.engines = engines;
    this.disposed = disposed;
    this.followDocuments = followDocuments;
  }

  @Override
  public void published(DemoSite.Listing files) {
    if (disposed.getAsBoolean()) return;
    site.publishDesignFiles(files);
    followDocuments.run();
    tree.refresh();
    lsp.watchedFilesChanged();
  }

  @Override
  public List<Findings.Finding> liveFindings() {
    return Findings.of(site, Findings.Source.LIVE);
  }

  @Override
  public @Nullable Engine solveEngine() {
    return disposed.getAsBoolean() || !EngineReadiness.accepts(lsp.state())
        ? null
        : engines.current().orElse(null);
  }

  @Override
  public @Nullable LanguageServer openEngine(@Nullable LanguageContext context) {
    if (disposed.getAsBoolean() || !EngineReadiness.accepts(lsp.state())) return null;
    var world = site.world().orElse(null);
    if (world != null) {
      var engine = engines.current().orElse(null);
      if (engine == null) return null;
      var session = new LanguageServerSession();
      new SiteScope(site).connect(session, engine);
      return session;
    }
    return engines
        .current()
        .map(engine ->
            new LiveLanguageServer(
                List.of(engine.executable().toString(), "serve"),
                site.root(),
                engine.environment(),
                context))
        .orElse(null);
  }
}
