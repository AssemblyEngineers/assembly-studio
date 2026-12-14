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
import org.assemblyengine.studio.contracts.ServerConfiguration;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.settings.StudioPreferences;

/// Local choices only. Loading these does not contact an engine or establish artifact validity.
record CommandDefaults(
    Path site,
    List<String> snapshots,
    List<String> registries,
    List<String> plans,
    List<String> receipts,
    List<String> rollbackReceipts,
    Map<String, List<String>> views,
    Map<String, List<String>> renders,
    ServerChoices serverChoices,
    SiteState.Region region,
    Map<String, SiteState.Region> regions,
    AssetArchiveStore archives,
    String archive,
    InspectorStore inspector,
    String snapshot,
    String registry,
    String plan,
    String receipt,
    Map<String, String> labels,
    Map<String, String> receiptKinds) {
  static final String NOT_CHECKABLE =
      "Check takes an Apply receipt. To see whether this rollback restored the blocks, fetch the"
          + " world and compare it with the snapshot from before the Apply.";
  static final String APPLY_RECORDED = "Apply recorded";
  static final String NO_COMPLETED_APPLY = "No completed Apply receipt found";

  CommandDefaults {
    snapshots = List.copyOf(snapshots);
    registries = List.copyOf(registries);
    plans = List.copyOf(plans);
    receipts = List.copyOf(receipts);
    rollbackReceipts = List.copyOf(rollbackReceipts);
    views = Map.copyOf(views);
    renders = Map.copyOf(renders);
    regions = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(regions));
    labels = Map.copyOf(labels);
    receiptKinds = Map.copyOf(receiptKinds);
  }

  /// Whether the engine's Check takes this receipt: an Apply receipt, or one whose kind the site's
  /// records do not give, which the engine then judges.
  boolean checkable(String receipt) {
    return ReceiptEligibility.checkReason(receiptKinds.get(receipt)) == null;
  }

  CommandDefaults withReceiptKind(String id, String kind) {
    if (kind.equals(receiptKinds.get(id))) return this;
    var kinds = new HashMap<>(receiptKinds);
    kinds.put(id, kind);
    return withReceiptKinds(kinds);
  }

  CommandDefaults withReceiptKinds(Map<String, String> kinds) {
    return new CommandDefaults(
        site,
        snapshots,
        registries,
        plans,
        receipts,
        rollbackReceipts,
        views,
        renders,
        serverChoices,
        region,
        regions,
        archives,
        archive,
        inspector,
        snapshot,
        registry,
        plan,
        receipt,
        labels,
        kinds);
  }

  CommandDefaults(
      Path site,
      List<String> snapshots,
      List<String> registries,
      List<String> plans,
      List<String> receipts,
      List<String> rollbackReceipts,
      Map<String, List<String>> views,
      Map<String, List<String>> renders,
      Path configuration,
      List<String> servers,
      String server,
      SiteState.Region region,
      Map<String, SiteState.Region> regions,
      AssetArchiveStore archives,
      String archive,
      InspectorStore inspector,
      String snapshot,
      String registry,
      String plan,
      String receipt) {
    this(
        site,
        snapshots,
        registries,
        plans,
        receipts,
        rollbackReceipts,
        views,
        renders,
        new ServerChoices(configuration, servers, server, null),
        region,
        regions,
        archives,
        archive,
        inspector,
        snapshot,
        registry,
        plan,
        receipt,
        Map.of(),
        Map.of());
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
    var planChoices =
        plansShown
            ? PlanChoices.read(site, plans, state.planned(), forms.contains(CommandForm.NOTE))
            : PlanChoices.EMPTY;
    var serverChoices = serverDefaults(site, preferences, state);
    var archives = AssetArchiveStore.forSite(preferences, site, site.getFileName().toString());
    var region = state.region() == null ? siteRegion(site) : state.region();
    return new CommandDefaults(
        site,
        snapshots,
        registries,
        plans,
        receipts,
        rollbackReceipts,
        planChoices.views(),
        planChoices.renders(),
        serverChoices,
        region,
        state.regions(),
        archives,
        archives.read().map(Path::toString).orElse(""),
        new InspectorStore(
            preferences == null ? null : preferences.directory().resolve("inspector.txt")),
        choose(snapshots, acceptedSnapshot, rememberedSnapshot),
        choose(registries, acceptedRegistry, rememberedRegistry),
        CommandPickers.first(plans),
        CommandPickers.first(receipts),
        labels(
            site,
            stored,
            plans,
            receipts,
            completedApplies,
            state.planned(),
            planChoices.made(),
            used),
        forms.contains(CommandForm.CHECK) ? receiptKinds(site, receipts) : Map.of());
  }

  private static Map<String, String> receiptKinds(Path site, List<String> receipts) {
    var kinds = new HashMap<String, String>();
    for (var id : receipts) {
      var kind = ReceiptInspection.recordedKind(site, id);
      if (kind != null) kinds.put(id, kind);
    }
    return kinds;
  }

  private static String selector(LanguageContext.Input input) {
    return input == null ? null : input.selector();
  }

  /// Reads a plan's picker values and provenance together so labels use the inspected manifest.
  private record PlanChoices(
      Map<String, List<String>> views,
      Map<String, List<String>> renders,
      Map<String, CommandFlow.Inputs> made) {
    private static final PlanChoices EMPTY = new PlanChoices(Map.of(), Map.of(), Map.of());

    static PlanChoices read(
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
      return new PlanChoices(views, renders, made);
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
    return CommandPickers.first(available);
  }

  CommandDefaults selected(String selectedPlan, String selectedReceipt) {
    return new CommandDefaults(
        site,
        snapshots,
        registries,
        plans,
        receipts,
        rollbackReceipts,
        views,
        renders,
        serverChoices,
        region,
        regions,
        archives,
        archive,
        inspector,
        snapshot,
        registry,
        choose(plans, selectedPlan, plan),
        choose(receipts, selectedReceipt, receipt),
        labels,
        receiptKinds);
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

  /// Why a form has no servers file and server to offer, which decides what it offers instead.
  enum Trouble {
    /// The site remembers no file and none is in a place Studio looks.
    NO_FILE,
    /// The site remembers a file that is no longer there.
    FILE_GONE,
    /// The file is there and cannot be read as a servers file.
    UNREADABLE,
    /// The file no longer has the server the site remembers.
    SERVER_GONE,
    /// The file has no server that lists the site.
    NOT_LISTED,
    /// The file is in the site's folder, where Studio never reads or makes one.
    IN_SITE
  }

  /// Whether `file` is, or would be, in the folder of `site`. Reads the disk, so not for the event
  /// thread.
  static boolean inSite(Path site, Path file) {
    return siteRefusal(site, file, false) != null;
  }

  /// Why `file` may not be a servers file for `site`, or null when it may. Reads the disk, so not
  /// for the event thread.
  ///
  /// A servers file holds keys, and a site folder is what people share, so a file there is never
  /// read, remembered or made. The path is tried as written, with its `..` taken out, and with its
  /// links followed both before and after that: `d/../servers.json` is one file when `d` is a
  /// folder and another when `d` is a link. A link in the site to a file elsewhere is in the folder
  /// that gets shared, and a link elsewhere to a file in the site, or a site opened through a link,
  /// leaves the keys in it all the same. Each case is worded as what it is: a file that is not made
  /// yet cannot be moved, and a link is not the file.
  ///
  /// @param named whether to name the site's folder, where "this site" would not say which
  static String siteRefusal(Path site, Path file, boolean named) {
    if (site == null || file == null) return null;
    var folder = site.toAbsolutePath().normalize();
    var realFolder = real(folder, 0);
    var written = file.toAbsolutePath();
    var plain = written.normalize();
    Path where = null;
    for (var real : List.of(real(written, 0), real(plain, 0))) {
      if (real.startsWith(folder) || real.startsWith(realFolder)) {
        where = real;
        break;
      }
    }
    boolean spelledInside = plain.startsWith(folder) || plain.startsWith(realFolder);
    if (where == null && !spelledInside) return null;
    String place = named ? "the site folder " + folder : "this site's folder";
    String rule = " A servers file holds keys and must not be in a site folder.";
    if (where == null) {
      return file
          + " is a link in "
          + place
          + " to a file elsewhere."
          + rule
          + " Choose the file itself, by the path it really has.";
    }
    // Said by the path the person gave when that is where the file is, and with where it leads
    // when a link stands between the two.
    boolean direct = spelledInside || where.equals(plain);
    String subject = direct ? file.toString() : file + " leads to " + where + ", which";
    if (!Files.exists(written)) {
      return subject + " would be in " + place + "." + rule + " Choose a place outside the site.";
    }
    return "The servers file "
        + subject
        + " is in "
        + place
        + "."
        + rule
        + (direct ? " Move it out of the site" : " Move " + where + " out of the site")
        + ", then choose it again.";
  }

  /// The real path of the nearest folder above `path` that is there, with the rest of `path` after
  /// it, so a file that is not made yet is still placed where it would be. A link whose target is
  /// not there is followed by what it says, since making the file would make it at the target.
  private static Path real(Path path, int followed) {
    var rest = new java.util.ArrayDeque<Path>();
    for (Path at = path; at != null; at = at.getParent()) {
      Path real = null;
      try {
        real = at.toRealPath();
      } catch (IOException | RuntimeException absent) {
        try {
          // More links than any real chain has means a loop, which leads nowhere.
          if (followed < 40 && Files.isSymbolicLink(at)) {
            var target = at.resolveSibling(Files.readSymbolicLink(at)).toAbsolutePath();
            real = real(target, followed + 1);
          }
        } catch (IOException | RuntimeException unreadable) {
          // Treated as a name that is not there.
        }
      }
      if (real != null) {
        for (var name : rest) real = real.resolve(name);
        return real.normalize();
      }
      if (at.getFileName() != null) rest.addFirst(at.getFileName());
    }
    return path.normalize();
  }

  private static ServerChoices inSiteChoices(String refusal) {
    // No path is kept: nothing may be read from it, added to it or made in its place.
    return new ServerChoices(null, List.of(), "", new Problem(Trouble.IN_SITE, refusal));
  }

  record Problem(Trouble kind, String message) {}

  /// @param configuration the servers file, or the path a remembered one had when it is gone and
  ///   its folder is not, or null when there is none
  /// @param problem why there is nothing to choose from, or null when there is
  /// @param notice what the person should know before choosing, such as that the remembered server
  ///   left the file or is no longer a sandbox, or null. A form with a notice waits for the person
  ///   and never opens straight onto a review.
  /// @param facts what the file says of each matching server, for the site to remember
  record ServerChoices(
      Path configuration,
      List<String> matching,
      String preferred,
      Problem problem,
      String notice,
      Map<String, SiteState.ServerFacts> facts) {
    ServerChoices {
      matching = List.copyOf(matching);
      facts = Map.copyOf(facts);
    }

    ServerChoices(Path configuration, List<String> matching, String preferred, Problem problem) {
      this(configuration, matching, preferred, problem, null, Map.of());
    }
  }

  /// The servers file and server every command form starts with.
  ///
  /// The file and server the site was made from, or last ran a command with, come first. A site
  /// that remembers a file never falls back to another one: a file that has gone, or one that lost
  /// the remembered server, is said to be so, and the person chooses what replaces it. Only a site
  /// that remembers no file uses the server chosen in the Servers window, then `servers.json` in
  /// Studio's configuration folder. The Engine has no place of its own to look: every command names
  /// its file with `--servers`, and its contract keeps the file out of the site.
  static ServerChoices serverDefaults(Path site, StudioPreferences preferences, SiteState state) {
    state = state == null ? SiteState.empty() : state;
    if (state.serversFile() != null) {
      return remembered(site, state.serversFile(), state.server(), state.serverFacts());
    }
    var selection = preferences == null ? null : preferences.serverSelection().orElse(null);
    if (selection != null && Files.isRegularFile(selection.configuration())) {
      return readServers(site, selection.configuration(), state.server(), selection.serverName());
    }
    if (preferences != null) {
      var shared = preferences.directory().resolve("servers.json");
      if (Files.isRegularFile(shared)) return readServers(site, shared, state.server(), null);
    }
    // Never the site folder: a servers file holds keys, and a site is what people share.
    return noFile();
  }

  private static ServerChoices noFile() {
    return new ServerChoices(
        null, List.of(), "", new Problem(Trouble.NO_FILE, "No servers file found."));
  }

  private static ServerChoices remembered(
      Path site, Path file, String server, SiteState.ServerFacts known) {
    // A site that remembers a file in its own folder has none Studio will use.
    var refusal = siteRefusal(site, file, false);
    if (refusal != null) return inSiteChoices(refusal);
    if (!Files.isRegularFile(file)) {
      // A new file can take the old one's place only while its folder is still there.
      var parent = file.getParent();
      return new ServerChoices(
          parent != null && Files.isDirectory(parent) ? file : null,
          List.of(),
          "",
          new Problem(Trouble.FILE_GONE, "This site's servers file is no longer at " + file + "."));
    }
    List<ServerConfiguration.Server> servers;
    try {
      file = file.toRealPath();
      servers = ServerConfiguration.read(file).servers();
    } catch (IOException | ServerConfiguration.ReadException | RuntimeException unreadable) {
      return unreadable(file);
    }
    var matching = matching(site, servers);
    if (server != null && servers.stream().noneMatch(entry -> entry.name().equals(server))) {
      var gone = "The server " + server + " is no longer in " + file + ".";
      if (matching.isEmpty()) {
        return new ServerChoices(file, List.of(), "", new Problem(Trouble.SERVER_GONE, gone));
      }
      // Other servers in the file list the site, so one can be picked here. None is picked for
      // the person: which server a command reaches is theirs to say.
      return new ServerChoices(
          file,
          matching,
          "",
          null,
          gone + " Choose a server that lists this site, or choose another servers file.",
          facts(site, servers));
    }
    // The remembered server is still in the file. When it no longer lists the site, another
    // server that does is offered and not chosen: a different server is the person's choice.
    var preferred =
        server == null
            ? matching.size() == 1 ? matching.getFirst() : ""
            : matching.contains(server) ? server : "";
    return new ServerChoices(
        file,
        matching,
        preferred,
        matching.isEmpty() ? notListed(file) : null,
        matching.isEmpty() ? null : changed(file, server, known, servers),
        facts(site, servers));
  }

  /// What differs between the server the site remembers and the entry of that name now, or null.
  ///
  /// A servers file replaced at the same path can point a remembered name at another world. Its
  /// sandbox mark and its port are what decide where a command lands and whether it can be rolled
  /// back, so a change to either is said before anything is reviewed.
  private static String changed(
      Path file, String server, SiteState.ServerFacts known, List<ServerConfiguration.Server> now) {
    if (server == null) return null;
    var entry = now.stream().filter(e -> e.name().equals(server)).findFirst().orElse(null);
    if (entry == null) return null;
    return changed(file, server, known, new SiteState.ServerFacts(entry.sandbox(), entry.port()));
  }

  /// As above, for facts already read: a review compares the server it froze with these, so a file
  /// replaced while a form was open is said as plainly as one replaced before it opened.
  static String changed(
      Path file, String server, SiteState.ServerFacts known, SiteState.ServerFacts entry) {
    if (known == null || entry == null) return null;
    var changes = new java.util.ArrayList<String>();
    if (known.sandbox() && !entry.sandbox()) changes.add("is no longer marked as a sandbox");
    if (!known.sandbox() && entry.sandbox()) changes.add("is now marked as a sandbox");
    if (known.port() != entry.port()) {
      changes.add("is now on port " + entry.port() + ", not " + known.port());
    }
    if (changes.isEmpty()) return null;
    return "Since this site last used it, the server "
        + server
        + " "
        + String.join(" and ", changes)
        + " in "
        + file
        + ". Check that it is still the server you mean before you run a command.";
  }

  static ServerChoices readServers(
      Path site, Path configuration, String remembered, String global) {
    var refusal = siteRefusal(site, configuration, false);
    if (refusal != null) return inSiteChoices(refusal);
    if (!Files.isRegularFile(configuration)) {
      return noFile();
    }
    try {
      configuration = configuration.toRealPath();
      var servers = ServerConfiguration.read(configuration).servers();
      var matching = matching(site, servers);
      var preferred =
          remembered != null && matching.contains(remembered)
              ? remembered
              : global != null && matching.contains(global)
                  ? global
                  : matching.size() == 1 ? matching.getFirst() : "";
      return new ServerChoices(
          configuration,
          matching,
          preferred,
          matching.isEmpty() ? notListed(configuration) : null,
          null,
          facts(site, servers));
    } catch (IOException | ServerConfiguration.ReadException | RuntimeException unreadable) {
      return unreadable(configuration);
    }
  }

  /// Whether the server's entry lists the site, which the Engine requires before it reaches it.
  static boolean lists(Path site, ServerConfiguration.Server server) {
    var folder = site.toAbsolutePath().normalize();
    return server.sites().stream()
        .anyMatch(path -> Path.of(path).toAbsolutePath().normalize().equals(folder));
  }

  private static List<String> matching(Path site, List<ServerConfiguration.Server> servers) {
    return servers.stream()
        .filter(server -> lists(site, server))
        .map(ServerConfiguration.Server::name)
        .sorted()
        .toList();
  }

  private static Map<String, SiteState.ServerFacts> facts(
      Path site, List<ServerConfiguration.Server> servers) {
    var facts = new LinkedHashMap<String, SiteState.ServerFacts>();
    for (var server : servers) {
      if (lists(site, server)) {
        facts.put(server.name(), new SiteState.ServerFacts(server.sandbox(), server.port()));
      }
    }
    return facts;
  }

  private static Problem notListed(Path file) {
    return new Problem(Trouble.NOT_LISTED, "No server in " + file + " lists this site.");
  }

  private static ServerChoices unreadable(Path file) {
    return new ServerChoices(
        file,
        List.of(),
        "",
        new Problem(Trouble.UNREADABLE, "Studio could not read the servers file " + file + "."));
  }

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
