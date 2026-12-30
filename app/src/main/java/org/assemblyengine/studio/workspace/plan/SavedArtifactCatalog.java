package org.assemblyengine.studio.workspace.plan;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import org.assemblyengine.studio.artifacts.ReceiptInspection;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.contracts.EngineFinding;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.workspace.command.ArtifactDate;
import org.assemblyengine.studio.workspace.command.CommandFlow;
import org.assemblyengine.studio.workspace.command.CommandFlowFacts;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.command.PlanEvidence;
import org.assemblyengine.studio.workspace.command.PlanHistory;
import org.assemblyengine.studio.workspace.command.PlanInputScope;
import org.assemblyengine.studio.workspace.command.PlanProvenance;
import org.assemblyengine.studio.workspace.command.SiteArtifactReads;
import org.jspecify.annotations.Nullable;

/// Evidence from the last accepted site read. The catalog, dates, command facts and confirmation
/// describe the same publications. The detail selection and its independent reads can lag behind.
/// All changes happen on the event thread.
public final class SavedArtifactCatalog {
  private record Publication(
      long generation,
      SiteArtifacts.Snapshot artifacts,
      Map<String, ArtifactDate> dates,
      CommandFlow.Facts facts,
      SiteState.@Nullable Planned confirmation,
      PlanInputScope inputScope,
      PlanHistory.SnapshotTicks ticks) {
    private static final Publication EMPTY =
        new Publication(
            0,
            new SiteArtifacts.Snapshot(List.of(), List.of()),
            Map.of(),
            CommandFlow.Facts.EMPTY,
            null,
            PlanInputScope.EMPTY,
            PlanHistory.SnapshotTicks.EMPTY);

    Publication withCommandFacts(
        CommandFlow.Facts facts, SiteState.@Nullable Planned confirmation) {
      return new Publication(generation, artifacts, dates, facts, confirmation, inputScope, ticks);
    }

    Publication withTick(String selector, SiteArtifacts.@Nullable SnapshotFacts facts) {
      return new Publication(
          generation,
          artifacts,
          dates,
          this.facts,
          confirmation,
          inputScope,
          ticks.withRead(selector, facts));
    }
  }

  public record Published(@Nullable String expiredResult) {}

  record ReceiptDetails(SiteArtifacts.Receipt metadata, String date) {}

  private Publication current = Publication.EMPTY;
  private @Nullable PlanResult keptResult;

  /// A server or confirmation change can precede its refresh request. Reject that completed read
  /// before it changes any evidence or has its dates saved to preferences.
  @Nullable Published publish(
      SiteArtifactReads.Catalog read,
      @Nullable String server,
      SiteState.@Nullable Planned confirmation) {
    if (!Objects.equals(server, read.artifacts().server())
        || !Objects.equals(confirmation, read.confirmation())) return null;
    current =
        new Publication(
            read.generation(),
            read.artifacts(),
            read.dates(),
            read.facts(),
            read.confirmation(),
            read.inputScope(),
            new PlanHistory.SnapshotTicks(read.ticks(), read.usedSnapshot()));
    return new Published(followResult(read.generation()));
  }

  public boolean loaded() {
    return current.generation() != 0;
  }

  public SiteArtifacts.Snapshot artifacts() {
    return current.artifacts();
  }

  public Map<String, ArtifactDate> dates() {
    return current.dates();
  }

  public CommandFlow.Facts facts() {
    return current.facts();
  }

  PlanFreshness freshness(CommandFlow.Inputs used) {
    return new PlanFreshness(facts(), artifacts(), current.confirmation(), used);
  }

  Set<String> affectedDesigns(Path site, @Nullable List<Path> paths) {
    return current.inputScope().affected(site, paths);
  }

  boolean checkingDesign(Set<String> affected) {
    var checking = facts().checkingDesign(affected);
    if (checking == facts()) return false;
    current = current.withCommandFacts(checking, current.confirmation());
    return true;
  }

  void readFailed() {
    if (loaded())
      current = current.withCommandFacts(facts().withoutDesignEvidence(), current.confirmation());
  }

  /// A checked stage choice can change the preferred plan without changing any artifact files. The
  /// comparison and command target must follow the same confirmation immediately.
  void prefer(SiteState.Planned confirmation) {
    var plan = plan(confirmation.planId());
    if (CommandFlowFacts.confirmation(plan, confirmation) == null) return;
    var listed = Objects.requireNonNull(plan); // A confirmation is only found for a plan.
    current =
        current.withCommandFacts(
            facts().preferring(listed, CommandFlowFacts.lastMadeFrom(plan, confirmation)),
            confirmation);
  }

  /// Confirming an existing publication can leave its file older than other saved plans. Only the
  /// default summary follows this preference. Explicit browsing is owned by the selection.
  @Nullable String summaryPlan(CommandFlow.Inputs used, boolean dirty) {
    if (artifacts().plans().isEmpty()) return null;
    var recent = artifacts().plans().getFirst();
    var preferred = freshness(used).currentPlan(dirty);
    var confirmation = current.confirmation();
    if (confirmation != null
        && confirmation.planId().equals(preferred)
        && (!confirmation.alternatives().isEmpty()
            || !recent.modified().isAfter(Instant.ofEpochMilli(confirmation.createdAt()))))
      return preferred;
    return recent.id();
  }

  public SiteArtifacts.@Nullable Receipt receipt(String id) {
    for (var receipt : artifacts().receipts()) if (receipt.id().equals(id)) return receipt;
    return null;
  }

  SiteArtifacts.Receipt receiptMetadata(String id) {
    var receipt = receipt(id);
    return receipt == null ? unknownReceipt(id) : receipt;
  }

  /// The detail and catalog are independent reads. A recycled receipt number must not borrow the
  /// date of the plan, operation or server the list previously recorded under that number.
  ReceiptDetails receiptDetails(String id, ReceiptInspection.@Nullable Receipt inspected) {
    var saved = receiptMetadata(id);
    if (inspected != null && !sameReceipt(saved, inspected))
      return new ReceiptDetails(unknownReceipt(id), ArtifactDate.fileTime(null));
    return new ReceiptDetails(saved, date(id, saved.modified()));
  }

  private static SiteArtifacts.Receipt unknownReceipt(String id) {
    return new SiteArtifacts.Receipt(id, "", "", "unavailable", "", Instant.EPOCH);
  }

  private static boolean sameReceipt(SiteArtifacts.Receipt saved, ReceiptInspection.Receipt read) {
    return saved.planId().equals(read.planId())
        && saved.kind().equals(read.kind())
        && saved.server().equals(read.server());
  }

  public String date(String id, @Nullable Instant modified) {
    return ArtifactDate.label(dates(), id, modified);
  }

  private SiteArtifacts.@Nullable Plan plan(String id) {
    for (var plan : artifacts().plans()) if (plan.id().equals(id)) return plan;
    return null;
  }

  public @Nullable String applyReceipt(String plan) {
    return PlanHistory.applyOf(artifacts(), plan);
  }

  public @Nullable String stoppedPartway(String plan) {
    return PlanHistory.stoppedPartway(artifacts(), plan);
  }

  PlanPane.Metadata metadata(
      PlanProvenance displayed,
      CommandFlow.Inputs used,
      boolean dirty,
      Predicate<String> applicable) {
    var freshness = freshness(used);
    var id = displayed.id();
    var version = displayed.manifestFingerprint();
    var design = freshness.inspectedDesignNote(id, version, dirty);
    // The inspection can remain on screen after the catalog finds a same-ID replacement.
    if (!freshness.matchesDisplayedVersion(id, version))
      return new PlanPane.Metadata(
          ArtifactDate.fileTime(displayed.modified()), PlanPane.ApplyReceipt.NOT_CHECKED, design);
    var plan = freshness.plan(id);
    if (plan == null)
      return new PlanPane.Metadata(
          date(id, displayed.modified()), PlanPane.ApplyReceipt.NOT_CHECKED, design);
    var rollback = PlanHistory.rollbackOf(artifacts(), id);
    var applied =
        plan.applied()
            ? PlanPane.ApplyReceipt.RECORDED
            : rollback != null
                ? PlanPane.ApplyReceipt.ROLLED_BACK
                : PlanPane.ApplyReceipt.NOT_FOUND;
    return new PlanPane.Metadata(
        date(id, plan.modified()),
        applied,
        design,
        rollback == null
            ? ""
            : AppliedChanges.rolledBack(
                rollback, dates(), freshness.compare(id, dirty) == null && applicable.test(id)));
  }

  public PlanEvidence.Findings findings(
      String id, @Nullable String version, LocalCommandRuns runs, Path site) {
    var date = dates().get(id);
    if (date != null && date.provesInPlace(version)) return PlanEvidence.Findings.ALL_IN_PLACE;
    if (version != null) {
      for (var entry : runs.historyForCanonical(site, "planGeneration").reversed()) {
        var finished = entry.finishedPlan(id, version);
        if (finished != null) {
          if (version.equals(entry.inPlaceManifest())) return PlanEvidence.Findings.ALL_IN_PLACE;
          return finished.findings().stream().anyMatch(EngineFinding::alreadyInPlace)
              ? PlanEvidence.Findings.SOME_IN_PLACE
              : PlanEvidence.Findings.NONE;
        }
      }
    }
    return PlanEvidence.Findings.NONE;
  }

  public PlanHistory.World planWorld(String id, @Nullable String version, CommandFlow.Inputs used) {
    return freshness(used).planWorld(id, version, current.ticks(), artifacts().server());
  }

  public PlanHistory.@Nullable World siteWorld(CommandFlow.Inputs used) {
    return current.ticks().siteWorld(artifacts(), used, artifacts().server());
  }

  @Nullable String unreadSnapshot(@Nullable String selector) {
    return selector == null || current.ticks().checked(selector) ? null : selector;
  }

  void recordTick(String selector, SiteArtifacts.@Nullable SnapshotFacts facts) {
    current = current.withTick(selector, facts);
  }

  /// A result can arrive before a catalog knows its plan. Only reads begun after the result may
  /// establish its catalog baseline. Where the result already knows the manifest, the first
  /// eligible read must still match it.
  String keepResult(String plan, long after, @Nullable String version) {
    keptResult = new PlanResult(plan, after, new Revision(null, version), null);
    return keptResult.key();
  }

  private @Nullable String followResult(long generation) {
    var kept = keptResult;
    if (kept == null || generation <= kept.after()) return null;
    var saved = plan(kept.plan());
    if (saved != null) {
      var revision = Revision.of(saved);
      if (kept.plans() == null && kept.revision().matchesKnownVersion(revision)) {
        var ids =
            artifacts().plans().stream()
                .map(SiteArtifacts.Plan::id)
                .collect(Collectors.toUnmodifiableSet());
        keptResult = new PlanResult(kept.plan(), kept.after(), revision, ids);
        return null;
      }
      if (kept.plans() != null
          && kept.revision().equals(revision)
          && artifacts().plans().stream().allMatch(plan -> kept.plans().contains(plan.id())))
        return null;
    }
    keptResult = null;
    return kept.key();
  }

  private record PlanResult(
      String plan, long after, Revision revision, @Nullable Set<String> plans) {
    String key() {
      return "plan " + plan;
    }
  }

  private record Revision(@Nullable Instant modified, @Nullable String version) {
    static Revision of(SiteArtifacts.Plan plan) {
      var provenance = PlanProvenance.fromCatalog(plan);
      return new Revision(provenance.modified(), provenance.manifestFingerprint());
    }

    boolean matchesKnownVersion(Revision actual) {
      return version == null || version.equals(actual.version);
    }
  }
}
