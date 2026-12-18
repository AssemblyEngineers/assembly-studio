package org.assemblyengine.studio.workspace;

import java.util.function.Consumer;
import org.assemblyengine.studio.workspace.command.SiteArtifactReads;

/// Where a window's finished work goes on, given each continuation once it is ready. In Studio each
/// runs at once on the event thread. A test holds one back to finish it at a moment it chooses.
///
/// @param catalog publishes a finished read of the site's saved plans and receipts
/// @param detail publishes a finished read of the plan or receipt on show
/// @param reloadAfterSave reloads a file once the save its reload asked for has finished
record WorkspaceDeliveries(
    Consumer<Runnable> catalog, Consumer<Runnable> detail, Consumer<Runnable> reloadAfterSave)
    implements SiteArtifactReads.Deliveries {
  static final WorkspaceDeliveries IMMEDIATE =
      new WorkspaceDeliveries(Runnable::run, Runnable::run, Runnable::run);
}
