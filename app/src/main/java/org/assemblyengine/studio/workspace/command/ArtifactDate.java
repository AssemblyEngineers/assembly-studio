package org.assemblyengine.studio.workspace.command;

import java.nio.file.Path;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.ui.Dates;

/**
 * Plan confirmation can repeat for an existing plan. Neither that time nor a file's modification
 * time is the time the engine first made the plan.
 *
 * @param inPlaceManifest the manifest for which Create plan found every declared element already in
 *     place, independently of which run supplied the date
 */
public record ArtifactDate(Instant time, String source, String inPlaceManifest) {
  ArtifactDate(Instant time, String source) {
    this(time, source, null);
  }

  public boolean provesInPlace(String version) {
    return version != null && version.equals(inPlaceManifest);
  }

  static Map<String, ArtifactDate> recorded(
      Path site,
      SiteState.Planned saved,
      LocalCommandRuns local,
      MutationRuns mutations,
      List<SiteArtifacts.Receipt> catalog) {
    return recorded(site, saved, local, mutations, catalog, Map.of());
  }

  /// @param remembered the dates an earlier window saved, which the run history of this one no
  ///   longer holds. Without them a restart showed a file's time in their place, and a receipt's
  ///   file is written again when its Apply is rolled back.
  static Map<String, ArtifactDate> recorded(
      Path site,
      SiteState.Planned saved,
      LocalCommandRuns local,
      MutationRuns mutations,
      List<SiteArtifacts.Receipt> catalog,
      Map<String, SiteState.Dated> remembered) {
    return recorded(site, saved, local, mutations, catalog, remembered, null);
  }

  static Map<String, ArtifactDate> recorded(
      Path site,
      SiteState.Planned saved,
      LocalCommandRuns local,
      MutationRuns mutations,
      SiteArtifacts.Snapshot catalog,
      Map<String, SiteState.Dated> remembered) {
    var plans = new HashMap<String, SiteArtifacts.Plan>();
    for (var plan : catalog.plans()) plans.put(plan.id(), plan);
    return recorded(site, saved, local, mutations, catalog.receipts(), remembered, plans);
  }

  private static Map<String, ArtifactDate> recorded(
      Path site,
      SiteState.Planned saved,
      LocalCommandRuns local,
      MutationRuns mutations,
      List<SiteArtifacts.Receipt> catalog,
      Map<String, SiteState.Dated> remembered,
      Map<String, SiteArtifacts.Plan> plans) {
    var dates = new HashMap<String, ArtifactDate>();
    var receipts = new HashMap<String, SiteArtifacts.Receipt>();
    for (var receipt : catalog) receipts.put(receipt.id(), receipt);
    remembered.forEach(
        (id, date) -> restoreDate(dates, id, date, receipts.get(id), site, saved, plans));
    if (saved != null) {
      recordConfirmation(dates, saved, plans);
      for (var variant : saved.alternatives())
        recordConfirmation(dates, saved.confirmationOf(variant), plans);
    }
    for (var entry : local.history(site, "planGeneration")) {
      var plan = entry.planConfirmation();
      if (plan != null && holdsForPlan(plan, plans)) {
        var version = plans == null ? null : entry.inPlaceManifest();
        var date = new ArtifactDate(Instant.ofEpochMilli(plan.createdAt()), "Confirmed", version);
        dates.merge(plan.planId(), date, ArtifactDate::later);
      }
    }
    for (var run : mutations.history(site)) {
      var seen = run.evidence().orElse(null);
      if (seen == null || seen.store() == null || seen.newReceipts().isEmpty()) continue;
      seen(
          dates,
          receipts,
          seen.observedAt(),
          Set.copyOf(seen.newReceipts()),
          seen.store().receipts().stream()
              .map(o -> new Observed(o.id(), o.planId(), o.kind(), o.server()))
              .toList());
    }
    return Map.copyOf(dates);
  }

  private static void restoreDate(
      Map<String, ArtifactDate> dates,
      String id,
      SiteState.Dated date,
      SiteArtifacts.Receipt receipt,
      Path site,
      SiteState.Planned saved,
      Map<String, SiteArtifacts.Plan> plans) {
    var plan = plans == null ? null : plans.get(id);
    var version = date.inPlaceManifest();
    boolean sameManifest =
        version != null
            && plan != null
            && plan.designInputs() != null
            && version.equals(plan.designInputs().manifestFingerprint());
    if (date.receipt().isEmpty()
        ? receipt == null && (sameManifest || matchesPlanDate(id, date, saved, plans))
        : receipt != null && date.receipt().equals(identity(site, receipt))) {
      dates.put(
          id,
          new ArtifactDate(
              Instant.ofEpochMilli(date.at()), date.source().label, sameManifest ? version : null));
    }
  }

  private static void recordConfirmation(
      Map<String, ArtifactDate> dates,
      SiteState.Planned saved,
      Map<String, SiteArtifacts.Plan> plans) {
    if (holdsForPlan(saved, plans))
      dates.merge(saved.planId(), plan(saved.planId(), null, saved), ArtifactDate::later);
  }

  private static boolean holdsForPlan(
      SiteState.Planned observed, Map<String, SiteArtifacts.Plan> plans) {
    if (plans == null) return true;
    return CommandFlowFacts.confirmation(plans.get(observed.planId()), observed) != null;
  }

  private static boolean matchesPlanDate(
      String id,
      SiteState.Dated date,
      SiteState.Planned saved,
      Map<String, SiteArtifacts.Plan> plans) {
    if (plans == null) return true;
    if (saved != null) {
      if (saved.planId().equals(id) && date.at() == saved.createdAt())
        return holdsForPlan(saved, plans);
      for (var variant : saved.alternatives())
        if (variant.planId().equals(id) && variant.createdAt() == date.at())
          return holdsForPlan(saved.confirmationOf(variant), plans);
    }
    var plan = plans.get(id);
    return plan == null || plan.modified().toEpochMilli() <= date.at();
  }

  /// A receipt as a run's evidence saw it in the store.
  record Observed(String id, String planId, String kind, String server) {}

  /// Dates the receipts this window's runs added. They replace a saved date: what this window saw
  /// is the newer record, and a saved date of a reused receipt number must not hide it.
  static void seen(
      Map<String, ArtifactDate> dates,
      Map<String, SiteArtifacts.Receipt> receipts,
      Instant observedAt,
      Set<String> added,
      List<Observed> observations) {
    for (var observation : observations) {
      var now = receipts.get(observation.id());
      // Receipt numbers can be reused if someone replaces the local store.
      if (now != null
          && added.contains(now.id())
          && now.planId().equals(observation.planId())
          && now.kind().equals(observation.kind())
          && now.server().equals(observation.server())) {
        dates.put(now.id(), new ArtifactDate(observedAt, "Seen by Studio"));
      }
    }
  }

  // All evidence admitted here refers to the catalog's manifest. A later run can confirm the
  // same plan ID against other inputs without supplying evidence for that manifest.
  private static ArtifactDate later(ArtifactDate a, ArtifactDate b) {
    var kept = a.time().isAfter(b.time()) ? a : b;
    var version = a.inPlaceManifest() == null ? b.inPlaceManifest() : a.inPlaceManifest();
    return new ArtifactDate(kept.time(), kept.source(), version);
  }

  /// What a saved receipt date belongs to: the plan, kind and server, and a digest of the receipt's
  /// request, which the engine writes once. A receipt number given again by a replaced store then
  /// does not take the old date. A request that cannot be read is `-`.
  static String identity(Path site, SiteArtifacts.Receipt receipt) {
    return receipt.planId()
        + " "
        + receipt.kind()
        + " "
        + receipt.server()
        + " "
        + requestDigest(site, receipt.id());
  }

  private static final int MAX_REQUEST_BYTES = 1024 * 1024;

  private static String requestDigest(Path site, String id) {
    if (site == null || !id.matches("r-[0-9]{12}")) return "-";
    var file = site.resolve("receipts").resolve(id).resolve("request.json");
    try (var in =
        java.nio.file.Files.newInputStream(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
      var bytes = in.readNBytes(MAX_REQUEST_BYTES + 1);
      if (bytes.length > MAX_REQUEST_BYTES) return "-";
      var digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes);
      return java.util.HexFormat.of().formatHex(digest, 0, 8);
    } catch (java.io.IOException | java.security.NoSuchAlgorithmException unreadable) {
      return "-";
    }
  }

  /// The dates to save for the next window: the ones Studio recorded, never a file's own time.
  ///
  /// @param previous the dates saved before. A saved receipt date whose receipt is not in the list
  ///   now is kept: a list read while the store was being written can be empty for a moment, and
  ///   saving then would lose every receipt's date.
  static Map<String, SiteState.Dated> remember(
      Path site,
      Map<String, ArtifactDate> dates,
      List<SiteArtifacts.Receipt> catalog,
      Map<String, SiteState.Dated> previous) {
    var receipts = new HashMap<String, SiteArtifacts.Receipt>();
    for (var receipt : catalog) receipts.put(receipt.id(), receipt);
    var kept = new HashMap<String, SiteState.Dated>();
    previous.forEach((id, date) -> {
      if (!date.receipt().isEmpty() && !receipts.containsKey(id)) kept.put(id, date);
    });
    dates.forEach((id, date) -> {
      if (date.time() == null) return;
      var receipt = receipts.get(id);
      for (var source : SiteState.DateSource.values())
        if (source.label.equals(date.source()))
          kept.put(
              id,
              new SiteState.Dated(
                  date.time().toEpochMilli(),
                  source,
                  receipt == null ? "" : identity(site, receipt),
                  false,
                  receipt == null ? date.inPlaceManifest() : null));
    });
    return Map.copyOf(kept);
  }

  public static String label(Map<String, ArtifactDate> recorded, String id, Instant modified) {
    var known = recorded.get(id);
    return known == null ? fileTime(modified) : known.label();
  }

  static ArtifactDate plan(String id, Instant modified, SiteState.Planned confirmation) {
    return confirmation != null && confirmation.planId().equals(id)
        ? new ArtifactDate(Instant.ofEpochMilli(confirmation.createdAt()), "Confirmed")
        : new ArtifactDate(modified, "File modified");
  }

  String label() {
    return time == null ? "Date unavailable" : source + " " + Dates.format(time);
  }

  public static String fileTime(Instant time) {
    return time == null || time.equals(Instant.EPOCH)
        ? "Date unavailable"
        : "File modified " + Dates.format(time);
  }
}
