package org.assemblyengine.studio.workspace.command;

import java.nio.file.Path;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.assemblyengine.studio.artifacts.InspectionRecordInspection;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.artifacts.ReceiptInspection;
import org.assemblyengine.studio.artifacts.ReceiptStoreInspection;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.workspace.site.SiteComponents;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.assemblyengine.studio.workspace.site.SnapshotExtent;
import org.jspecify.annotations.Nullable;

/// Disk reads for one site. The saved artifact list and its detail pane can refresh independently.
/// Selecting a receipt supersedes a plan read, and vice versa.
public final class SiteArtifactReads implements AutoCloseable {
  public record Catalog(
      long generation,
      SiteState.@Nullable Planned confirmation,
      @Nullable String usedSnapshot,
      SiteArtifacts.Snapshot artifacts,
      Map<String, ArtifactDate> dates,
      CommandFlow.Facts facts,
      PlanInputScope inputScope,
      DemoSite.Listing designs,
      List<String> components,
      Optional<SnapshotExtent.SiteBounds> bounds,
      Map<String, SiteState.Dated> remember,
      Map<String, SiteArtifacts.SnapshotFacts> ticks) {}

  public record PlanDisplay(
      PlanInspection.Result plan, Instant modified, InspectionRecordInspection.Result record) {
    public static PlanDisplay read(SiteScope scope, String id) {
      var world = scope.world();
      return world == null
          ? read(scope.root(), id)
          : new PlanDisplay(
              PlanInspection.inspect(world, id),
              SiteArtifacts.planModified(world, id),
              InspectionRecordInspection.inspect(world, id));
    }

    public static PlanDisplay read(Path site, String id) {
      var modified = SiteArtifacts.planModified(site, id);
      var plan = PlanInspection.inspect(site, id);
      var snapshot = plan.manifest() == null ? null : plan.manifest().provenance().snapshot();
      var record = InspectionRecordInspection.inspect(site, id, snapshot);
      return new PlanDisplay(plan, modified, record);
    }
  }

  public record ReceiptDisplay(
      ReceiptInspection.Result receipt, @Nullable String rollbackStoreProblem) {}

  /// Where finished reads go on, given each continuation once it is ready. The window passes its
  /// own deliveries, so these reads need nothing else from it.
  public interface Deliveries {
    /// Publishes each finished catalog read.
    Consumer<Runnable> catalog();

    /// Publishes each finished detail read.
    Consumer<Runnable> detail();
  }

  private final DemoSite site;
  private final SiteScope scope;
  private final LocalCommandRuns local;
  private final MutationRuns mutations;
  private final LatestRead catalog;
  private final LatestRead details;
  private final LatestRead tick = new LatestRead();
  private long generation;
  private boolean readingPlan;
  private @Nullable String tickSelector;

  /// @param deliveries publishes each finished catalog and detail read
  public SiteArtifactReads(
      DemoSite site, LocalCommandRuns local, MutationRuns mutations, Deliveries deliveries) {
    this.site = site;
    scope = new SiteScope(site);
    this.local = local;
    this.mutations = mutations;
    catalog = new LatestRead(deliveries.catalog());
    details = new LatestRead(deliveries.detail());
  }

  public long generation() {
    return generation;
  }

  public boolean scanning() {
    return catalog.pending();
  }

  void tickDeliveryForTest(Consumer<Runnable> delivery) {
    tick.deliveryForTest(delivery);
  }

  public boolean readingPlan() {
    return details.pending() && readingPlan;
  }

  public boolean readingReceipt() {
    return details.pending() && !readingPlan;
  }

  /// Retire a read that could have passed an affected input before the write. Keep the artifact
  /// inspection available for review while the next catalog establishes current design evidence.
  public void cancelCatalog() {
    catalog.cancel();
  }

  /// Capture the server, dates and selectors together on the event thread. Even the applied status
  /// of an otherwise identical plan depends on the selected server.
  public void refresh(
      SiteState.@Nullable Planned confirmed,
      SiteState state,
      @Nullable String usedSnapshot,
      Supplier<DemoSite.Listing> discovery,
      Consumer<Catalog> publish,
      Consumer<Throwable> failed) {
    long request = ++generation;
    catalog.start(() -> read(request, confirmed, state, usedSnapshot, discovery), publish, failed);
  }

  private Catalog read(
      long request,
      SiteState.@Nullable Planned confirmed,
      SiteState state,
      @Nullable String usedSnapshot,
      Supplier<DemoSite.Listing> discovery)
      throws Exception {
    var root = site.root();
    if (site.isDemo()) {
      return new Catalog(
          request,
          confirmed,
          usedSnapshot,
          SiteArtifacts.read(root),
          Map.of(),
          CommandFlow.Facts.EMPTY,
          PlanInputScope.EMPTY,
          DemoSite.Listing.none(),
          List.of(),
          SnapshotExtent.readSiteBounds(scope),
          Map.of(),
          Map.of());
    }
    var designs = discovery.get();
    var world = scope.world();
    var artifacts =
        world == null
            ? SiteArtifacts.read(root, state.server())
            : SiteArtifacts.read(world, state.server());
    var dates = ArtifactDate.recorded(root, confirmed, local, mutations, artifacts, state.dates());
    var facts = CommandFlowFacts.read(scope, designs.files(), artifacts, confirmed);
    // Establishing receipt identity requires reading the request file, even to save a date.
    return new Catalog(
        request,
        confirmed,
        usedSnapshot,
        artifacts,
        dates,
        facts,
        new PlanInputScope(world, designs.files(), artifacts.plans()),
        designs,
        SiteComponents.read(scope),
        SnapshotExtent.readSiteBounds(scope),
        ArtifactDate.remember(root, dates, artifacts.receipts(), state.dates()),
        snapshotTicks(scope, artifacts, confirmed, facts.snapshots(), usedSnapshot));
  }

  public void plan(String id, Consumer<PlanDisplay> publish, Consumer<Throwable> failed) {
    readingPlan = true;
    details.start(() -> PlanDisplay.read(scope, id), publish, failed);
  }

  public void receipt(String id, Consumer<ReceiptDisplay> publish, Consumer<Throwable> failed) {
    readingPlan = false;
    details.start(() -> readReceipt(id), publish, failed);
  }

  private ReceiptDisplay readReceipt(String id) {
    var world = scope.world();
    var result =
        world == null
            ? ReceiptInspection.inspect(site.root(), id)
            : ReceiptInspection.inspect(world, id);
    var receipt = result.receipt();
    var problem =
        !site.isDemo() && receipt != null && ReceiptEligibility.rollbackReason(receipt) == null
            ? (world == null
                    ? ReceiptStoreInspection.inspect(site.root())
                    : ReceiptStoreInspection.inspect(world))
                .rollbackStoreProblem()
            : null;
    return new ReceiptDisplay(result, problem);
  }

  public void clearDetails() {
    details.cancel();
  }

  /// The catalog and the selected snapshot can both establish a tick. Each new catalog retires the
  /// supplemental read, since it may already have checked the same file.
  public void snapshotTick(
      @Nullable String selector,
      BiConsumer<String, SiteArtifacts.@Nullable SnapshotFacts> publish) {
    if (selector == null) {
      clearSnapshotTick();
    } else if (!tick.pending() || !selector.equals(tickSelector)) {
      tickSelector = selector;
      tick.start(
          () -> snapshotFacts(scope, selector),
          facts -> publish.accept(selector, facts),
          failure -> publish.accept(selector, null));
    }
  }

  public void clearSnapshotTick() {
    tick.cancel();
    tickSelector = null;
  }

  @Override
  public void close() {
    catalog.close();
    details.close();
    tick.close();
  }

  /// The tick of each world snapshot a plan was made from, and of each the site could use, read off
  /// the event thread. The site's own snapshot is among those it could use, so the Inspector can
  /// tell when a run wrote to the world after it was fetched. A tile of a whole-site fetch is the
  /// same fetch as its manifest, so only the manifest is read.
  ///
  /// @param used the digest of the snapshot the site uses, read even when it is such a tile, or
  ///   null when Studio does not know it
  static Map<String, SiteArtifacts.SnapshotFacts> snapshotTicks(
      Path root,
      SiteArtifacts.Snapshot artifacts,
      SiteState.@Nullable Planned confirmed,
      List<StoredInputs.Stored> stored,
      @Nullable String used) {
    return snapshotTicks(SiteScope.legacy(root), artifacts, confirmed, stored, used);
  }

  private static SiteArtifacts.@Nullable SnapshotFacts snapshotFacts(
      SiteScope scope, @Nullable String digest) {
    var world = scope.world();
    return world == null
        ? SiteArtifacts.snapshotFacts(scope.root(), digest)
        : SiteArtifacts.snapshotFacts(world, digest);
  }

  private static Map<String, SiteArtifacts.SnapshotFacts> snapshotTicks(
      SiteScope scope,
      SiteArtifacts.Snapshot artifacts,
      SiteState.@Nullable Planned confirmed,
      List<StoredInputs.Stored> stored,
      @Nullable String used) {
    var digests = new java.util.LinkedHashSet<String>();
    for (var plan : artifacts.plans())
      digests.add(CommandFlowFacts.lastMadeFrom(plan, confirmed).snapshot());
    for (var file : stored) if (!file.partOfFetch()) digests.add(file.digest());
    digests.add(used);
    var ticks = new HashMap<String, SiteArtifacts.SnapshotFacts>();
    for (var digest : digests) {
      if (digest == null) continue;
      var tick = snapshotFacts(scope, digest);
      if (tick != null) ticks.put(digest, tick);
    }
    return Map.copyOf(ticks);
  }
}
