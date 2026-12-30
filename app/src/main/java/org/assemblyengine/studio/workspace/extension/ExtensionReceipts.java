package org.assemblyengine.studio.workspace.extension;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import org.assemblyengine.studio.api.SiteFiles;
import org.assemblyengine.studio.artifacts.ReceiptStoreInspection;
import org.assemblyengine.studio.cli.MutationReview;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.workspace.command.CommandConfirmation;
import org.assemblyengine.studio.workspace.command.ServerChoices;
import org.assemblyengine.studio.workspace.plan.SavedArtifactCatalog;
import org.assemblyengine.studio.workspace.site.SiteMemory;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.jspecify.annotations.Nullable;

/// The receipts an extension may ask about and open: the receipt that applied an element, with the
/// command that would roll it back, and opening a receipt by its ID.
///
/// An extension reads the receipt store off the event thread, from a root it was given. It may open
/// only a receipt such a read verified for it or one the published catalog lists, so an extension
/// cannot open the detail on an ID it made up. After [#close] it opens nothing.
public final class ExtensionReceipts {
  private final SiteScope scope;
  private final WorkspaceEngine engines;
  private final @Nullable SiteMemory memory;
  private final @Nullable StudioPreferences preferences;
  private final SavedArtifactCatalog saved;
  private final Consumer<String> show;
  // Written by reads off the event thread, read when a receipt is opened on it.
  private final Set<String> verified = ConcurrentHashMap.newKeySet();
  private volatile boolean closed;

  /// @param scope the site's folder, whose remembered servers file names the receipt's server
  /// @param engines the engine a roll-back command would run with
  /// @param memory the site's remembered server file, or null for a site that keeps none
  /// @param preferences where servers outside the site are kept, or null
  /// @param saved the published catalog, whose receipts an extension may open
  /// @param show shows a receipt in the Plan pane
  public ExtensionReceipts(
      SiteScope scope,
      WorkspaceEngine engines,
      @Nullable SiteMemory memory,
      @Nullable StudioPreferences preferences,
      SavedArtifactCatalog saved,
      Consumer<String> show) {
    this.scope = scope;
    this.engines = engines;
    this.memory = memory;
    this.preferences = preferences;
    this.saved = saved;
    this.show = show;
  }

  /// The receipt that applied `element` in the receipt store under `root`, read on the caller's
  /// thread.
  public SiteFiles.AppliedReceipt applied(Path root, String element) {
    var world = scope.world();
    if (world != null && !root.equals(world.root())) return new SiteFiles.Unknown();
    var lookup =
        world == null
            ? ReceiptStoreInspection.appliedReceipt(root, element)
            : ReceiptStoreInspection.appliedReceipt(world, element);
    if (!lookup.known()) return new SiteFiles.Unknown();
    var receipt = lookup.receipt();
    if (receipt == null) return new SiteFiles.NotApplied();
    verified.add(receipt.id());
    // The command review here only captures legacy receipts.
    return new SiteFiles.Applied(
        receipt.id(), world == null ? rollbackCommand(root, receipt) : Optional.empty());
  }

  /// Opens a receipt an extension named.
  ///
  /// @return whether it was one the extension may open, and so opened
  public boolean open(String id) {
    if (closed || !(verified.contains(id) || saved.receipt(id) != null)) return false;
    show.accept(id);
    return true;
  }

  public void close() {
    closed = true;
  }

  private Optional<String> rollbackCommand(Path root, ReceiptStoreInspection.Receipt receipt) {
    var engine = engines.current().orElse(null);
    if (engine == null) return Optional.empty();
    // The receipt names its server; the file is the one the site remembers.
    var state = memory == null ? SiteState.empty() : memory.state();
    var servers =
        ServerChoices.initial(scope.root(), preferences, state.withServer(receipt.server()));
    if (!servers.matching().contains(receipt.server())) return Optional.empty();
    try {
      var review =
          MutationReview.capture(
              MutationReview.Mode.ROLLBACK,
              engine,
              root,
              // A server can only match when it was read from a file.
              Objects.requireNonNull(servers.configuration()),
              receipt.server(),
              receipt.id());
      return Optional.of(CommandConfirmation.commands(List.of(review.invocation())));
    } catch (MutationReview.ReviewException unavailable) {
      return Optional.empty();
    }
  }
}
