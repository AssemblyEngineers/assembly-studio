package org.assemblyengine.studio.workspace.engine;

import java.nio.file.Path;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.settings.StudioPreferences.SiteContext;
import org.assemblyengine.studio.workspace.command.CommandFlow;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.jspecify.annotations.Nullable;

/// The world snapshot and block list a site uses, which every plan, the toolbar and an Apply review
/// compare against. Each is null when Studio does not know it.
///
/// With an engine connected they are the ones it accepted. A restarted engine that refused the
/// files the last one had uses none, and Studio does not know what it will be given instead, so
/// nothing is claimed: a plan made from the refused snapshot would otherwise read as current. While
/// no engine is connected they are the ones chosen for the site, which the next engine selects,
/// with the files of a fetch made meanwhile in place of any the user did not choose. A site nobody
/// trusted uses none that Studio knows of.
///
/// Every answer is read afresh from the engine and the startup, so it holds no state of its own.
public final class SiteInputs {
  private static final SiteContext NONE = new SiteContext(null, null);

  private final LanguageServer lsp;
  private final @Nullable LanguageStartup startup;
  private final SiteScope scope;

  /// @param startup what starts the site's engine, or null for a site with none, such as the demo,
  ///   which then has no fetch waiting for an engine
  /// @param root the site's folder, where its block lists are stored
  public SiteInputs(LanguageServer lsp, @Nullable LanguageStartup startup, Path root) {
    this(lsp, startup, SiteScope.legacy(root));
  }

  public SiteInputs(LanguageServer lsp, @Nullable LanguageStartup startup, SiteScope scope) {
    this.lsp = lsp;
    this.startup = startup;
    this.scope = scope;
  }

  /// The inputs as the engine selects them, by their selectors.
  public SiteContext selectors() {
    var accepted = lsp.context().orElse(null);
    if (accepted == null
        && lsp instanceof LanguageServerSession session
        && session.savedInputFailure().isPresent()) return NONE;
    var chosen =
        accepted != null
            ? selectors(accepted)
            : lsp.chosenContext().map(SiteInputs::selectors).orElse(NONE);
    // A restarted engine first takes the files the last one had, and only then the fetch that
    // waited. Until it has answered for the fetch, the fetch still stands over what it accepted,
    // or the plan of the earlier snapshot would read as current for that moment.
    return startup == null ? chosen : startup.afterPendingFetch(chosen);
  }

  /// The inputs as a plan names them. A plan made from an older snapshot is as out of date with the
  /// engine stopped as with it running, and Apply must not take the place of Create plan in the
  /// toolbar because the engine was stopped.
  public CommandFlow.Inputs used() {
    var used = selectors();
    return CommandFlow.Inputs.fromSelectors(used.snapshot(), used.registry());
  }

  /// Whether the builder trusted the site's engine to start. A site with no startup, such as the
  /// demo, has nothing to trust.
  public boolean trusted() {
    return startup == null || startup.trusted();
  }

  /// Whether the site uses the stored world snapshot of this digest.
  public boolean usesSnapshot(String digest) {
    return digest.equals(used().snapshot());
  }

  /// The stored block list the site uses, or null when it uses none or names one Studio cannot
  /// store.
  public @Nullable Path blockListFile() {
    var registry = used().registry();
    if (registry == null || !registry.matches("[0-9a-f]{64}")) return null;
    return scope.root().resolve(scope.store() + "/registry").resolve(registry + ".json");
  }

  private static SiteContext selectors(LanguageContext context) {
    return new SiteContext(
        ServerStatus.selector(context.snapshot()), ServerStatus.selector(context.registry()));
  }
}
