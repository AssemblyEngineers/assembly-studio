package org.assemblyengine.studio.workspace;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.artifacts.ReceiptInspection;
import org.assemblyengine.studio.artifacts.ReceiptStoreInspection;
import org.assemblyengine.studio.artifacts.RenderInspection;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.settings.StudioPreferences;

/// Local choices only. Loading these does not contact an engine or establish artifact validity.
record CommandDefaults(
    Path site,
    Choices snapshots,
    Choices registries,
    Choices plans,
    PlanDetails planDetails,
    ReceiptChoices receipts,
    ServerChoices serverChoices,
    Regions regions,
    LocalFiles files,
    Map<String, String> labels) {
  static final String NOT_CHECKABLE =
      "Check takes an Apply receipt. To see whether this rollback restored the blocks, fetch the"
          + " world and compare it with the snapshot from before the Apply.";
  static final String APPLY_RECORDED = "Apply recorded";
  static final String NO_COMPLETED_APPLY = "No completed Apply receipt found";

  CommandDefaults {
    labels = Map.copyOf(labels);
  }

  /// A refreshed picker can suggest an item. Only the form knows whether the user has made a
  /// different choice since the read started.
  record Choices(List<String> ids, String preferred) {
    Choices {
      ids = List.copyOf(ids);
    }

    static Choices from(List<String> ids, String... preferences) {
      return new Choices(ids, choose(ids, preferences));
    }

    Choices preferring(String id) {
      return from(ids, id, preferred);
    }
  }

  record Regions(SiteState.Region current, Map<String, SiteState.Region> named) {
    Regions {
      named = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(named));
    }
  }

  record LocalFiles(AssetArchiveStore archives, String archive, InspectorStore inspector) {
    static LocalFiles read(Path site, StudioPreferences preferences) {
      var store = AssetArchiveStore.forSite(preferences, site, site.getFileName().toString());
      return new LocalFiles(
          store,
          store.read().map(Path::toString).orElse(""),
          new InspectorStore(
              preferences == null ? null : preferences.directory().resolve("inspector.txt")));
    }
  }

  CommandDefaults withReceipts(ReceiptChoices current) {
    return new CommandDefaults(
        site,
        snapshots,
        registries,
        plans,
        planDetails,
        current,
        serverChoices,
        regions,
        files,
        labels);
  }

  /// Call off the event thread, with the session's accepted context and current selections.
  static CommandDefaults load(
      Path site,
      StudioPreferences preferences,
      LanguageContext accepted,
      String selectedPlan,
      String selectedReceipt,
      SiteState state)
      throws IOException {
    return load(site, preferences, accepted, state, EnumSet.allOf(CommandForm.class))
        .selected(selectedPlan, selectedReceipt);
  }

  /// Picker data is scoped to the forms waiting for it. The selected artifact is inspected again
  /// once these choices have been read, so picker data cannot authorize an explicit handoff.
  static CommandDefaults load(
      Path site,
      StudioPreferences preferences,
      LanguageContext accepted,
      SiteState state,
      Set<CommandForm> forms)
      throws IOException {
    site = site.toAbsolutePath().normalize();
    state = state == null ? SiteState.empty() : state;
    var stored = StoredInputs.list(site);
    var remembered = preferences == null ? null : preferences.siteContext(site).orElse(null);
    var acceptedSnapshot = accepted == null ? null : selector(accepted.snapshot());
    var acceptedRegistry = accepted == null ? null : selector(accepted.registry());
    var rememberedSnapshot = remembered == null ? null : remembered.snapshot();
    var rememberedRegistry = remembered == null ? null : remembered.registry();
    var used =
        new CommandFlow.Inputs(
            SiteArtifacts.digest(acceptedSnapshot), SiteArtifacts.digest(acceptedRegistry));
    var snapshots =
        StoredInputs.choices(
                stored.snapshots(), used.snapshot(), SiteArtifacts.digest(rememberedSnapshot))
            .stream()
            .map(StoredInputs.Stored::digest)
            .distinct()
            .toList();
    var registries = stored.registries().stream().map(StoredInputs.Stored::digest).toList();
    var plans = newest(site.resolve(".ae/plans"), PlanInspection.discover(site).planIds());
    var receipts = newest(site.resolve("receipts"), ReceiptInspection.discover(site).receiptIds());
    boolean plansShown = forms.stream().anyMatch(CommandForm::usesPlan);
    var receiptStore =
        plansShown || forms.contains(CommandForm.ROLLBACK)
            ? ReceiptStoreInspection.inspect(site)
            : null;
    var completedApplies =
        receiptStore == null
            ? List.<ReceiptStoreInspection.Receipt>of()
            : receiptStore.completedApplies();
    var rollbackIds = receiptStore == null ? Set.<String>of() : receiptStore.rollbackCandidates();
    var rollbackReceipts = receipts.stream().filter(rollbackIds::contains).toList();
    var planDetails =
        plansShown
            ? PlanDetails.read(site, plans, state.planned(), forms.contains(CommandForm.NOTE))
            : PlanDetails.EMPTY;
    var region = state.region() == null ? siteRegion(site) : state.region();
    return new CommandDefaults(
        site,
        Choices.from(snapshots, acceptedSnapshot, rememberedSnapshot),
        Choices.from(registries, acceptedRegistry, rememberedRegistry),
        Choices.from(plans),
        planDetails,
        ReceiptChoices.read(site, receipts, rollbackReceipts, forms.contains(CommandForm.CHECK)),
        ServerChoices.initial(site, preferences, state),
        new Regions(region, state.regions()),
        LocalFiles.read(site, preferences),
        labels(
            site,
            stored,
            plans,
            receipts,
            completedApplies,
            state.planned(),
            planDetails.made(),
            used));
  }

  private static String selector(LanguageContext.Input input) {
    return input == null ? null : input.selector();
  }

  /// Reads a plan's picker values and provenance together so labels use the inspected manifest.
  record PlanDetails(
      Map<String, List<String>> views,
      Map<String, List<String>> renders,
      Map<String, CommandFlow.Inputs> made) {
    PlanDetails {
      views = copyLists(views);
      renders = copyLists(renders);
      made = Map.copyOf(made);
    }

    private static Map<String, List<String>> copyLists(Map<String, List<String>> source) {
      return source.entrySet().stream()
          .collect(
              Collectors.toUnmodifiableMap(
                  Map.Entry::getKey, entry -> List.copyOf(entry.getValue())));
    }

    static final PlanDetails EMPTY = new PlanDetails(Map.of(), Map.of(), Map.of());

    static PlanDetails read(
        Path site, List<String> plans, SiteState.Planned confirmation, boolean includeRenders) {
      var views = new LinkedHashMap<String, List<String>>();
      var renders = new LinkedHashMap<String, List<String>>();
      var made = new LinkedHashMap<String, CommandFlow.Inputs>();
      for (var plan : plans) {
        var manifest = PlanInspection.inspect(site, plan).manifest();
        if (manifest != null) {
          views.put(plan, manifest.views());
          var recorded = manifest.provenance();
          made.put(
              plan,
              CommandFlowFacts.lastMadeFrom(
                  new SiteArtifacts.Plan(
                      plan,
                      SiteArtifacts.planModified(site, plan),
                      false,
                      false,
                      SiteArtifacts.digest(recorded.snapshot()),
                      SiteArtifacts.digest(recorded.registry())),
                  confirmation));
        }
        if (includeRenders) renders.put(plan, savedRenders(site, plan));
      }
      return new PlanDetails(views, renders, made);
    }

    private static List<String> savedRenders(Path site, String plan) {
      return RenderInspection.inspect(site, plan).entries().stream()
          .filter(RenderInspection.Rendered.class::isInstance)
          .map(entry -> ".ae/plans/" + plan + "/renders/" + entry.filename())
          .filter(path -> Files.isRegularFile(site.resolve(path), LinkOption.NOFOLLOW_LINKS))
          .toList();
    }
  }

  static String choose(List<String> available, String... preferred) {
    for (var value : preferred) if (value != null && available.contains(value)) return value;
    return available.isEmpty() ? "" : available.getFirst();
  }

  CommandDefaults selected(String selectedPlan, String selectedReceipt) {
    return new CommandDefaults(
        site,
        snapshots,
        registries,
        plans.preferring(selectedPlan),
        planDetails,
        receipts.preferring(selectedReceipt),
        serverChoices,
        regions,
        files,
        labels);
  }

  private static Map<String, String> labels(
      Path site,
      StoredInputs stored,
      List<String> plans,
      List<String> receipts,
      List<ReceiptStoreInspection.Receipt> completedApplies,
      SiteState.Planned confirmation,
      Map<String, CommandFlow.Inputs> made,
      CommandFlow.Inputs used) {
    var labels = new LinkedHashMap<String, String>();
    for (var snapshot : stored.snapshots())
      labels.putIfAbsent(
          snapshot.digest(),
          ArtifactDate.fileTime(snapshot.modified())
              + " · "
              + (snapshot.kind().equals("manifest") ? "Whole site" : "Tile")
              + " · "
              + shortId(snapshot.digest()));
    for (var registry : stored.registries())
      labels.put(
          registry.digest(),
          ArtifactDate.fileTime(registry.modified()) + " · " + shortId(registry.digest()));

    var appliedPlans =
        completedApplies.stream()
            .map(ReceiptStoreInspection.Receipt::planId)
            .collect(Collectors.toSet());
    for (var id : plans) {
      boolean applied = appliedPlans.contains(id);
      labels.put(
          id,
          (confirmation != null && confirmation.planId().equals(id)
                  ? ArtifactDate.plan(id, null, confirmation).label()
                  : modified(site.resolve(".ae/plans").resolve(id).resolve("manifest.json")))
              + " · "
              + shortId(id)
              + " · "
              + (applied ? APPLY_RECORDED : NO_COMPLETED_APPLY)
              + olderInputs(stored, made.get(id), used));
    }
    for (var id : receipts)
      labels.put(
          id,
          modified(site.resolve("receipts").resolve(id).resolve("receipt.json"))
              + " · "
              + shortId(id));
    return labels;
  }

  /// What a plan's label adds when the plan was made from another world snapshot or block list than
  /// the site uses now. The plan can still be applied, so the picker says so and leaves the choice
  /// to the builder.
  private static String olderInputs(
      StoredInputs stored, CommandFlow.Inputs made, CommandFlow.Inputs used) {
    if (made == null) return "";
    String note =
        SnapshotAge.pickerNote(
            made,
            CommandFlowFacts.acceptedSnapshot(stored.snapshots(), made.snapshot()),
            used,
            CommandFlowFacts.acceptedSnapshot(stored.snapshots(), used.snapshot()));
    return note.isEmpty() ? "" : " · " + note;
  }

  static String modified(Path path) {
    try {
      return ArtifactDate.fileTime(
          Files.getLastModifiedTime(path, LinkOption.NOFOLLOW_LINKS).toInstant());
    } catch (IOException unavailable) {
      return "Date unavailable";
    }
  }

  static String shortId(String id) {
    if (id.startsWith("r-")) return "r-" + id.substring(2).replaceFirst("^0+(?!$)", "");
    return id.substring(0, Math.min(id.startsWith("p-") ? 10 : 8, id.length()));
  }

  private static List<String> newest(Path directory, List<String> ids) {
    var modified = new HashMap<String, Instant>();
    for (var id : ids) {
      try {
        modified.put(
            id,
            Files.getLastModifiedTime(
                    directory
                        .resolve(id)
                        .resolve(id.startsWith("p-") ? "manifest.json" : "receipt.json"),
                    LinkOption.NOFOLLOW_LINKS)
                .toInstant());
      } catch (IOException unreadable) {
        modified.put(id, Instant.MIN);
      }
    }
    return ids.stream()
        .sorted(
            Comparator.<String, Instant>comparing(modified::get)
                .reversed()
                .thenComparing(Comparator.reverseOrder()))
        .toList();
  }

  /// Said once by a form that needs a plan when the site has none, beside its Create plan… button.
  static final String NO_PLAN = "This site has no plan yet. Choose Create plan… to make one.";

  /// Only a literal site declaration supplies a region. An unreadable declaration stays unset.
  static SiteState.Region siteRegion(Path site) {
    var file = site.resolve("site.ae");
    try {
      if (Files.size(file) > 1024 * 1024) return null;
      var text = Files.readString(file).replaceAll("(?m)//[^\\n]*", "");
      var declaration =
          Pattern.compile("(?s)\\bsite\\s+[a-z][a-z0-9_]*\\s*\\{(.*?\\bbounds\\s*=\\s*\\{[^}]*})")
              .matcher(text);
      if (!declaration.find()) return null;
      var body = declaration.group(1);
      var dimension =
          Pattern.compile("\\bdimension\\s*=\\s*\"([a-z0-9_.-]+:[a-z0-9_./-]+)\"").matcher(body);
      var point = "\\s*\\[\\s*(-?\\d+)\\s*,\\s*-?\\d+\\s*,\\s*(-?\\d+)\\s*]";
      var min = Pattern.compile("\\bmin\\s*=" + point).matcher(body);
      var max = Pattern.compile("\\bmax\\s*=" + point).matcher(body);
      if (!dimension.find() || !min.find() || !max.find()) return null;
      int cx = Math.floorDiv(Integer.parseInt(min.group(1)), 16);
      int cz = Math.floorDiv(Integer.parseInt(min.group(2)), 16);
      int maxX = Math.floorDiv(Integer.parseInt(max.group(1)), 16);
      int maxZ = Math.floorDiv(Integer.parseInt(max.group(2)), 16);
      return new SiteState.Region(
          dimension.group(1),
          cx,
          cz,
          Math.addExact(Math.subtractExact(maxX, cx), 1),
          Math.addExact(Math.subtractExact(maxZ, cz), 1));
    } catch (IOException | IllegalArgumentException | ArithmeticException unavailable) {
      return null;
    }
  }
}
