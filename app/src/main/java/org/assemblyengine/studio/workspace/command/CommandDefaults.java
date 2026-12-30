package org.assemblyengine.studio.workspace.command;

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
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.artifacts.ReceiptInspection;
import org.assemblyengine.studio.artifacts.ReceiptStoreInspection;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.jspecify.annotations.Nullable;

/// Local choices only. Loading these does not contact an engine or establish artifact validity.
public record CommandDefaults(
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
  public static final String APPLY_RECORDED = "Apply recorded";
  public static final String NO_COMPLETED_APPLY = "No completed Apply recorded";
  private static final Pattern PREFIXED_DIGEST = Pattern.compile("sha256:([0-9a-f]{1,64})");

  public CommandDefaults {
    labels = Map.copyOf(labels);
  }

  String choiceLabel(String id) {
    var label = labels.getOrDefault(id, shortId(id));
    var status = receipts.statuses().get(id);
    return status == null ? label : label + " · " + ReceiptEligibility.stateLabel(status);
  }

  String choiceDescription(String id) {
    var refusal = receipts.checkRefusal(id);
    return refusal == null ? id : id + " · " + refusal;
  }

  /// A refreshed picker can suggest an item. Only the form knows whether the user has made a
  /// different choice since the read started.
  public record Choices(List<String> ids, @Nullable String preferred) {
    public Choices {
      ids = List.copyOf(ids);
    }

    static Choices from(List<String> ids, @Nullable String... preferences) {
      return new Choices(ids, choose(ids, preferences));
    }

    Choices preferring(@Nullable String id) {
      return from(ids, id, preferred);
    }
  }

  public record Regions(SiteState.@Nullable Region current, Map<String, SiteState.Region> named) {
    public Regions {
      named = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(named));
    }
  }

  public record LocalFiles(
      AssetArchiveStore archives, String archive, InspectorStore inspector, String inspectorName) {
    static LocalFiles read(Path site, @Nullable StudioPreferences preferences) {
      return read(site, preferences, true);
    }

    private static LocalFiles read(
        Path site, @Nullable StudioPreferences preferences, boolean readArchive) {
      var store = AssetArchiveStore.forSite(preferences, site, site.getFileName().toString());
      var inspector =
          new InspectorStore(
              preferences == null ? null : preferences.directory().resolve("inspector.txt"));
      return new LocalFiles(
          store,
          readArchive ? store.read().map(Path::toString).orElse("") : "",
          inspector,
          inspector.read());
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
      @Nullable StudioPreferences preferences,
      @Nullable LanguageContext accepted,
      @Nullable String selectedPlan,
      @Nullable String selectedReceipt,
      @Nullable SiteState state)
      throws IOException {
    return load(site, preferences, accepted, state, EnumSet.allOf(CommandForm.class))
        .selected(selectedPlan, selectedReceipt);
  }

  /// Picker data is scoped to the forms waiting for it. The selected artifact is inspected again
  /// once these choices have been read, so picker data cannot authorize an explicit handoff.
  static CommandDefaults load(
      Path site,
      @Nullable StudioPreferences preferences,
      @Nullable LanguageContext accepted,
      @Nullable SiteState state,
      Set<CommandForm> forms)
      throws IOException {
    return load(site, preferences, accepted, state, forms, true);
  }

  static CommandDefaults load(
      Path site,
      @Nullable StudioPreferences preferences,
      @Nullable LanguageContext accepted,
      @Nullable SiteState state,
      Set<CommandForm> forms,
      boolean readArchive)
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
    var rollbackIds = receiptStore == null ? Set.<String>of() : receiptStore.rollbackCandidates();
    var rollbackReceipts = receipts.stream().filter(rollbackIds::contains).toList();
    var planDetails =
        plansShown
            ? PlanDetails.read(
                site,
                plans,
                state.planned(),
                forms.contains(CommandForm.NOTE),
                stored,
                used,
                // Read above whenever a form that shows plans is waiting.
                Objects.requireNonNull(receiptStore))
            : PlanDetails.EMPTY;
    var region = state.region() == null ? siteRegion(site) : state.region();
    return new CommandDefaults(
        site,
        Choices.from(snapshots, acceptedSnapshot, rememberedSnapshot),
        Choices.from(registries, acceptedRegistry, rememberedRegistry),
        Choices.from(plans),
        planDetails,
        ReceiptChoices.read(
            site,
            receipts,
            rollbackReceipts,
            forms.contains(CommandForm.CHECK),
            receiptStore == null ? null : receiptStore.rollbackStoreProblem()),
        ServerChoices.initial(site, preferences, state),
        new Regions(region, state.regions()),
        LocalFiles.read(site, preferences, readArchive),
        labels(site, stored, receipts));
  }

  private static @Nullable String selector(LanguageContext.@Nullable Input input) {
    return input == null ? null : input.selector();
  }

  /// Reads a plan's picker values and provenance together so labels use the inspected manifest.
  record PlanDetails(
      Map<String, List<String>> views,
      Map<String, List<SavedRender>> renders,
      Map<String, PlanPickerLabel> labels) {
    PlanDetails {
      views = copyLists(views);
      renders = copyLists(renders);
      labels = Map.copyOf(labels);
    }

    private static <T> Map<String, List<T>> copyLists(Map<String, List<T>> source) {
      return source.entrySet().stream()
          .collect(
              Collectors.toUnmodifiableMap(
                  Map.Entry::getKey, entry -> List.copyOf(entry.getValue())));
    }

    static final PlanDetails EMPTY = new PlanDetails(Map.of(), Map.of(), Map.of());

    static PlanDetails read(
        Path site,
        List<String> plans,
        SiteState.@Nullable Planned confirmation,
        boolean includeRenders,
        StoredInputs stored,
        CommandFlow.Inputs used,
        ReceiptStoreInspection.Result receiptStore) {
      var views = new LinkedHashMap<String, List<String>>();
      var renders = new LinkedHashMap<String, List<SavedRender>>();
      var labels = new HashMap<String, PlanPickerLabel>();
      var byPlan =
          receiptStore.receipts().stream()
              .collect(Collectors.groupingBy(ReceiptStoreInspection.Receipt::planId));
      var usedSnapshot = CommandFlowFacts.acceptedSnapshot(stored.snapshots(), used.snapshot());
      for (var plan : plans) {
        var inspected = PlanInspection.inspect(site, plan);
        var manifest = inspected.manifest();
        if (manifest != null) views.put(plan, manifest.views());
        if (includeRenders) renders.put(plan, SavedRender.listed(site, plan));
        var modified = SiteArtifacts.planModified(site, plan);
        var provenance = PlanProvenance.fromInspection(plan, modified, inspected);
        // A date or inputs from a saved confirmation need an inspectable plan to attach to.
        var confirmed = manifest == null ? null : provenance.confirmation(confirmation);
        var made =
            manifest == null ? CommandFlow.Inputs.UNKNOWN : provenance.lastMadeFrom(confirmation);
        var date =
            confirmed == null
                ? ArtifactDate.fileTime(modified)
                : ArtifactDate.plan(plan, modified, confirmed).label();
        var madeSnapshot = CommandFlowFacts.acceptedSnapshot(stored.snapshots(), made.snapshot());
        labels.put(
            plan,
            new PlanPickerLabel(
                plan,
                date,
                SnapshotAge.pickerNote(made, madeSnapshot, used, usedSnapshot),
                SnapshotAge.rowNote(made, madeSnapshot, used, usedSnapshot),
                PlanPickerLabel.Receipts.read(receiptStore, byPlan.getOrDefault(plan, List.of()))));
      }
      return new PlanDetails(views, renders, labels);
    }
  }

  static String choose(List<String> available, @Nullable String... preferred) {
    for (var value : preferred) if (value != null && available.contains(value)) return value;
    return available.isEmpty() ? "" : available.getFirst();
  }

  CommandDefaults selected(@Nullable String selectedPlan, @Nullable String selectedReceipt) {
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

  private static Map<String, String> labels(Path site, StoredInputs stored, List<String> receipts) {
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

    for (var id : receipts)
      labels.put(
          id,
          modified(site.resolve("receipts").resolve(id).resolve("receipt.json"))
              + " · "
              + shortId(id));
    return labels;
  }

  public static String modified(Path path) {
    try {
      return ArtifactDate.fileTime(
          Files.getLastModifiedTime(path, LinkOption.NOFOLLOW_LINKS).toInstant());
    } catch (IOException unavailable) {
      return "Date unavailable";
    }
  }

  /// Shows up to eight hex digits for both bare file digests and Engine selectors.
  public static String shortId(String id) {
    if (id.startsWith("r-")) return "r-" + id.substring(2).replaceFirst("^0+(?!$)", "");
    var prefixedDigest = PREFIXED_DIGEST.matcher(id);
    var text = prefixedDigest.matches() ? prefixedDigest.group(1) : id;
    return text.substring(0, Math.min(id.startsWith("p-") ? 10 : 8, text.length()));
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
  public static final String NO_PLAN =
      "This site has no plan yet. Choose Create plan… to make one.";

  /// Only a literal site declaration supplies a region. An unreadable declaration stays unset.
  static SiteState.@Nullable Region siteRegion(Path site) {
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
