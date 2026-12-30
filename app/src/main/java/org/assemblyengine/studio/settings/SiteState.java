package org.assemblyengine.studio.settings;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/// What Studio remembers about one site between windows: the servers file and the server it was
/// made from or last ran a command with, the region last fetched or chosen, where the 3D view
/// looked from, which layers were shown, which overlay layers of modules were switched off, which
/// files were open and where the window was.
///
/// It is a value, kept by [SiteStateStore] outside the site. Every part may be absent, because a
/// site that has never been opened has none of it, and a part the store could not read is absent
/// the same way. Nothing here is a credential or reaches a world.
///
/// @param serversFile the absolute path of the servers file the site was made from or last ran a
///   command with, never anything the file holds, or null
/// @param server the name of the server entry the site is listed under, never its key, or null
/// @param serverFacts what the entry said the server was when the site last used it, so a file
///   replaced at the same path is noticed, or null when that is not known
/// @param region the region last fetched or chosen, or null
/// @param regions regions the user saved under a name, in the order they were saved
/// @param view the 3D view's camera and display options, or null when it was never saved
/// @param layers which layers of the 3D view are shown
/// @param tabs the open editor tabs
/// @param planned the active plan confirmation and its exact alternatives for the same inputs
/// @param window where the site's window was, or null when it was never saved
/// @param dates when Studio confirmed a plan or first saw a receipt, by the plan or receipt id. The
///   run history those come from lasts only while Studio runs, and a file's own time moves when the
///   engine writes it again, as a roll back does to the receipt it undoes.
/// @param hiddenOverlays the ids of the module overlay layers switched off in the key
public record SiteState(
    @Nullable Path serversFile,
    @Nullable String server,
    @Nullable ServerFacts serverFacts,
    @Nullable Region region,
    Map<String, Region> regions,
    @Nullable View view,
    Layers layers,
    Tabs tabs,
    @Nullable Planned planned,
    @Nullable Window window,
    Map<String, Dated> dates,
    Set<String> hiddenOverlays) {
  /// The most regions kept under a name.
  public static final int MAX_REGIONS = 100;

  /// The most editor tabs kept.
  public static final int MAX_TABS = 64;

  /// The most dates kept, the newest.
  public static final int MAX_DATES = 500;

  /// The most switched-off overlay layers kept.
  public static final int MAX_HIDDEN_OVERLAYS = 256;

  /// What a remembered date measures, in the words the interface gives it.
  public enum DateSource {
    CONFIRMED("Confirmed"),
    SEEN("Seen by Studio");

    public final String label;

    DateSource(String label) {
      this.label = label;
    }
  }

  /// A moment Studio recorded for a plan or a receipt.
  ///
  /// @param at milliseconds since the epoch
  /// @param receipt for a receipt, its plan and kind as `<plan> <kind>`, so a receipt number the
  ///   engine gives again, after the store was replaced, does not take the old date; empty for a
  ///   plan, whose id names its content
  /// @param inPlace the flag written by earlier versions of Studio, which did not check coverage
  /// @param inPlaceManifest the exact manifest whose elements the run found already in place, or
  ///   null. The run used the snapshot and block list named by that manifest.
  public record Dated(
      long at,
      DateSource source,
      String receipt,
      boolean inPlace,
      @Nullable String inPlaceManifest) {
    public Dated {
      if (at < 0 || source == null || receipt == null)
        throw new IllegalArgumentException("Invalid date");
      if (inPlaceManifest != null
          && (!receipt.isEmpty()
              || source != DateSource.CONFIRMED
              || !inPlaceManifest.matches("sha256:[0-9a-f]{64}")))
        throw new IllegalArgumentException("Invalid manifest digest for an in-place plan");
    }

    public Dated(long at, DateSource source, String receipt, boolean inPlace) {
      this(at, source, receipt, inPlace, null);
    }

    public Dated(long at, DateSource source, String receipt) {
      this(at, source, receipt, false);
    }
  }

  public SiteState(
      @Nullable Path serversFile,
      @Nullable String server,
      @Nullable ServerFacts serverFacts,
      @Nullable Region region,
      Map<String, Region> regions,
      @Nullable View view,
      Layers layers,
      Tabs tabs,
      @Nullable Planned planned,
      @Nullable Window window) {
    this(
        serversFile,
        server,
        serverFacts,
        region,
        regions,
        view,
        layers,
        tabs,
        planned,
        window,
        Map.of(),
        Set.of());
  }

  public SiteState {
    if (serversFile != null && !serversFile.isAbsolute()) {
      throw new IllegalArgumentException("a remembered servers file has an absolute path");
    }
    // Facts belong to a named server. Without the name they describe nothing.
    if (server == null) serverFacts = null;
    regions = Collections.unmodifiableMap(new LinkedHashMap<>(regions));
    layers = layers == null ? Layers.ALL : layers;
    tabs = tabs == null ? Tabs.NONE : tabs;
    dates = newest(dates == null ? Map.of() : dates);
    var hidden = hiddenOverlays == null ? Set.<String>of() : hiddenOverlays;
    hiddenOverlays =
        Collections.unmodifiableSet(
            new LinkedHashSet<>(hidden.stream().sorted().limit(MAX_HIDDEN_OVERLAYS).toList()));
  }

  private static Map<String, Dated> newest(Map<String, Dated> dates) {
    var kept = new LinkedHashMap<String, Dated>();
    dates.entrySet().stream()
        .sorted(
            java.util.Comparator.comparingLong(
                    (Map.Entry<String, Dated> entry) -> entry.getValue().at())
                .reversed()
                .thenComparing(Map.Entry::getKey))
        .limit(MAX_DATES)
        .forEach(entry -> kept.put(entry.getKey(), entry.getValue()));
    return Collections.unmodifiableMap(kept);
  }

  public SiteState withDates(Map<String, Dated> recorded) {
    return new SiteState(
        serversFile,
        server,
        serverFacts,
        region,
        regions,
        view,
        layers,
        tabs,
        planned,
        window,
        recorded,
        hiddenOverlays);
  }

  /// The state of a site Studio knows nothing about.
  public static SiteState empty() {
    return new SiteState(null, null, null, null, Map.of(), null, Layers.ALL, Tabs.NONE, null, null);
  }

  /// A successful plan run can return an existing content-addressed plan without changing its date.
  ///
  /// The engine leaves such a plan's files as they are, so its manifest keeps naming the snapshot
  /// of the first run. The confirmation therefore keeps what this run was given.
  ///
  /// @param snapshot the world snapshot the run named, as the 64 digits of its file, or null when
  ///   the run named it another way or an older Studio saved the confirmation
  /// @param registry the block list the run named, in the same form, or null
  /// @param manifestFingerprint the exact manifest generation returned by Create plan, or null for
  ///   older preferences that recorded only a hash of the design files
  /// @param designFingerprint the saved inputs confirmed by that run, or null if Studio could
  ///   identify the returned manifest but could not confirm the run's inputs
  /// @param stageChoice the stage evidence from this run, or null for older preferences
  /// @param alternatives stage choices with the same design and world inputs, newest confirmations
  ///   first. Each key identifies the manifest observed for its own run.
  public record Planned(
      String planId,
      @Nullable String designFingerprint,
      long createdAt,
      @Nullable String snapshot,
      @Nullable String registry,
      @Nullable String manifestFingerprint,
      @Nullable StageChoice stageChoice,
      List<StageVariant> alternatives) {
    public static final int MAX_ALTERNATIVES = 8;

    public Planned {
      if (!validId(planId)
          || createdAt < 0
          || !optionalDigest(designFingerprint)
          || !optionalDigest(snapshot)
          || !optionalDigest(registry)
          || (manifestFingerprint == null
              ? designFingerprint == null
              : !validManifest(manifestFingerprint)))
        throw new IllegalArgumentException("Invalid plan confirmation");
      var limit = stageChoice == null ? null : stageChoice.limit();
      if (limit != null
          && (designFingerprint == null
              || snapshot == null
              || registry == null
              || manifestFingerprint == null))
        throw new IllegalArgumentException("A stage choice needs an exact plan confirmation");
      alternatives = limit == null ? List.of() : bounded(planId, limit, alternatives);
    }

    public Planned(
        String planId,
        @Nullable String designFingerprint,
        long createdAt,
        @Nullable String snapshot,
        @Nullable String registry,
        @Nullable String manifestFingerprint) {
      this(
          planId,
          designFingerprint,
          createdAt,
          snapshot,
          registry,
          manifestFingerprint,
          null,
          List.of());
    }

    public Planned(
        String planId,
        String designFingerprint,
        long createdAt,
        @Nullable String snapshot,
        @Nullable String registry) {
      this(planId, designFingerprint, createdAt, snapshot, registry, null);
    }

    public Planned(String planId, String designFingerprint, long createdAt) {
      this(planId, designFingerprint, createdAt, null, null);
    }

    public @Nullable Integer stageLimit() {
      return stageChoice == null ? null : stageChoice.limit();
    }

    public boolean hasExactInputs() {
      return designFingerprint != null
          && snapshot != null
          && registry != null
          && manifestFingerprint != null;
    }

    public Planned withStage(@Nullable StageChoice choice, List<StageVariant> saved) {
      return new Planned(
          planId,
          designFingerprint,
          createdAt,
          snapshot,
          registry,
          manifestFingerprint,
          choice,
          saved);
    }

    /// A change of inputs starts a new set. Selecting an earlier choice keeps each observation's
    /// original time, including for the previously active choice.
    public Planned retaining(Planned previous) {
      if (!sharesStageInputs(previous)) return this;
      var recent = new ArrayList<StageVariant>();
      recent.add(previous.stageKey());
      recent.addAll(previous.alternatives);
      recent.sort(Comparator.comparingLong(StageVariant::createdAt).reversed());
      return withStage(stageChoice, recent);
    }

    /// An earlier confirmation can become active without replaying completed runs on reopen.
    public long latestConfirmationAt() {
      return alternatives.stream().mapToLong(StageVariant::createdAt).reduce(createdAt, Math::max);
    }

    public boolean alreadyObserved(Planned run) {
      if (!sharesStageInputs(run)) return equals(run);
      var key = run.stageKey();
      return key.equals(stageKey()) || alternatives.contains(key);
    }

    public Planned confirmationOf(StageVariant variant) {
      if (!alternatives.contains(variant))
        throw new IllegalArgumentException("Unknown stage choice");
      return new Planned(
          variant.planId(),
          designFingerprint,
          variant.createdAt(),
          snapshot,
          registry,
          variant.manifestFingerprint(),
          new StageChoice(variant.stageLimit()),
          List.of());
    }

    private boolean sharesStageInputs(Planned other) {
      return stageLimit() != null
          && other != null
          && other.stageLimit() != null
          && Objects.equals(designFingerprint, other.designFingerprint)
          && Objects.equals(snapshot, other.snapshot)
          && Objects.equals(registry, other.registry);
    }

    private StageVariant stageKey() {
      // Only a plan that shares stage inputs is keyed, and sharing them takes a stage limit.
      int limit = Objects.requireNonNull(stageLimit());
      return new StageVariant(planId, manifestFingerprint, createdAt, limit);
    }

    private static List<StageVariant> bounded(
        String active, int limit, List<StageVariant> alternatives) {
      var ids = new HashSet<>(List.of(active));
      var limits = new HashSet<>(List.of(limit));
      var kept = new ArrayList<StageVariant>();
      for (var variant : alternatives) {
        if (kept.size() == MAX_ALTERNATIVES) break;
        if (ids.contains(variant.planId()) || limits.contains(variant.stageLimit())) continue;
        ids.add(variant.planId());
        limits.add(variant.stageLimit());
        kept.add(variant);
      }
      return List.copyOf(kept);
    }
  }

  /// Zero records a plan made as a single stage. An unverified choice is distinct from a legacy
  /// confirmation that predates stage evidence.
  public record StageChoice(@Nullable Integer limit) {
    public static final StageChoice UNKNOWN = new StageChoice(null);

    public StageChoice {
      if (limit != null && !validStageLimit(limit))
        throw new IllegalArgumentException("Invalid stage limit");
    }
  }

  /// A key for another confirmed generation under the enclosing plan's exact input identity.
  public record StageVariant(
      String planId, @Nullable String manifestFingerprint, long createdAt, int stageLimit) {
    public StageVariant {
      if (!validId(planId)
          || !validManifest(manifestFingerprint)
          || createdAt < 0
          || !validStageLimit(stageLimit))
        throw new IllegalArgumentException("Invalid stage choice");
    }
  }

  private static boolean validId(String planId) {
    return planId != null && planId.matches("p-[0-9a-f]{16}");
  }

  private static boolean validManifest(@Nullable String fingerprint) {
    return fingerprint != null && fingerprint.matches("sha256:[0-9a-f]{64}");
  }

  private static boolean optionalDigest(@Nullable String digest) {
    return digest == null || digest.matches("[0-9a-f]{64}");
  }

  private static boolean validStageLimit(int limit) {
    return limit >= 0 && limit <= 2_000_000;
  }

  /// A box of chunks in one dimension, as `ae fetch` takes it.
  ///
  /// @param dimension the dimension's name, such as `minecraft:overworld`
  /// @param chunkX the chunk x of the box's corner
  /// @param chunkZ the chunk z of the box's corner
  /// @param countX how many chunks the box spans along x, at least one
  /// @param countZ how many chunks the box spans along z, at least one
  public record Region(String dimension, int chunkX, int chunkZ, int countX, int countZ) {
    public Region {
      if (dimension == null || dimension.isBlank()) {
        throw new IllegalArgumentException("a region is in a dimension");
      }
      if (countX < 1 || countZ < 1) {
        throw new IllegalArgumentException("a region spans at least one chunk each way");
      }
    }
  }

  /// Where the 3D view looks from.
  ///
  /// @param x the x of the point the camera looks at
  /// @param y the y of the point the camera looks at
  /// @param z the z of the point the camera looks at
  /// @param yaw the turn around the vertical axis, in radians
  /// @param pitch the angle above the horizon, in radians
  /// @param distance how far the camera is from the point it looks at
  public record Camera(double x, double y, double z, double yaw, double pitch, double distance) {
    public Camera {
      for (var number : new double[] {x, y, z, yaw, pitch, distance}) {
        if (!Double.isFinite(number)) {
          throw new IllegalArgumentException("a camera is made of finite numbers");
        }
      }
    }
  }

  /// The workspace's views and design selection.
  ///
  /// @param camera where the view looks from, or null until the scene has framed or the user moved
  ///   it
  /// @param framingGeneration the framing rules used when the camera was saved, or null for an
  ///   unversioned camera
  /// @param mode the view's mode by name, such as `SCENE` or `PLAN`
  /// @param seeThrough whether the user chose to draw terrain near the target translucent
  /// @param cutHeight the highest block level drawn by the old single-height cutaway, or null. A
  ///   cut that is only a height is saved this way, so earlier versions read it too.
  /// @param cutRegion the cut when it is more than a height, or null
  /// @param top the Top layer and its frame
  /// @param side the Side section and its frame
  /// @param selection the current element and address, independent of the source caret
  /// @param seeThroughElement the element the user chose to see through to, or null
  public record View(
      @Nullable Camera camera,
      @Nullable Integer framingGeneration,
      String mode,
      boolean seeThrough,
      @Nullable Integer cutHeight,
      @Nullable Slice top,
      @Nullable Slice side,
      @Nullable Selection selection,
      @Nullable CutBox cutRegion,
      @Nullable String seeThroughElement) {
    /// Design-first, surface-height framing. Earlier automatic poses must not pin a new window.
    public static final int FRAMING_GENERATION = 2;

    public View(
        @Nullable Camera camera,
        @Nullable Integer framingGeneration,
        String mode,
        boolean seeThrough,
        @Nullable Integer cutHeight,
        @Nullable Slice top,
        @Nullable Slice side,
        @Nullable Selection selection) {
      this(camera, framingGeneration, mode, seeThrough, cutHeight, top, side, selection, null);
    }

    public View(
        @Nullable Camera camera,
        @Nullable Integer framingGeneration,
        String mode,
        boolean seeThrough,
        @Nullable Integer cutHeight,
        @Nullable Slice top,
        @Nullable Slice side,
        @Nullable Selection selection,
        @Nullable CutBox cutRegion) {
      this(
          camera,
          framingGeneration,
          mode,
          seeThrough,
          cutHeight,
          top,
          side,
          selection,
          cutRegion,
          null);
    }

    public View {
      if (camera == null) framingGeneration = null;
      if (mode == null || mode.isBlank()) {
        throw new IllegalArgumentException("a view has a mode");
      }
    }
  }

  /// A cut region as saved. A bound that is null is open, and `active` names the face that Raise
  /// and Lower move.
  public record CutBox(
      @Nullable Integer minX,
      @Nullable Integer maxX,
      @Nullable Integer minY,
      @Nullable Integer maxY,
      @Nullable Integer minZ,
      @Nullable Integer maxZ,
      String active) {}

  /// A remembered layer or section and the last frame the builder looked through.
  public record Slice(int at, @Nullable SliceFrame frame) {}

  public record SliceFrame(
      long minX,
      long maxX,
      long minY,
      long maxY,
      long minZ,
      long maxZ,
      boolean centered,
      double zoom,
      double panX,
      double panY,
      int bottomInset) {
    public SliceFrame {
      if (minX > maxX
          || minY > maxY
          || minZ > maxZ
          || bottomInset < 0
          || !Double.isFinite(zoom)
          || zoom <= 0
          || !Double.isFinite(panX)
          || !Double.isFinite(panY)) throw new IllegalArgumentException("Invalid slice frame");
    }
  }

  /// The element is identified with its file so similarly named declarations stay distinct.
  public record Selection(
      String file, String element, @Nullable String member, int row, @Nullable String field) {
    public Selection {
      if (!OpenTab.relative(file)
          || element == null
          || element.isBlank()
          || row < -1
          || member == null && (row != -1 || field != null))
        throw new IllegalArgumentException("Invalid design selection");
    }
  }

  /// Which layers of the 3D view are shown.
  ///
  /// @param world the world's tiles
  /// @param design the design's tiles
  /// @param plan the cells the selected plan changes
  /// @param findings the markers at the cells findings point at
  /// @param review the cells a review of a proposal draws
  public record Layers(
      boolean world, boolean design, boolean plan, boolean findings, boolean review) {
    /// Every layer shown, as a window starts.
    public static final Layers ALL = new Layers(true, true, true, true, true);
  }

  /// A design file open in the editor.
  ///
  /// @param file the file's path relative to the site, with `/` between folders
  /// @param line the caret's 1-based line
  /// @param column the caret's 1-based column
  public record OpenTab(String file, int line, int column) {
    public OpenTab {
      if (!relative(file)) {
        throw new IllegalArgumentException("a tab is a path inside the site");
      }
      if (line < 1 || column < 1) {
        throw new IllegalArgumentException("a caret is at a 1-based line and column");
      }
    }

    private static boolean relative(String file) {
      if (file == null || file.isBlank() || file.length() > 1024) return false;
      if (file.startsWith("/") || file.contains("\\") || file.indexOf('\0') >= 0) return false;
      for (var part : file.split("/", -1)) {
        if (part.isEmpty() || part.equals(".") || part.equals("..")) return false;
      }
      return true;
    }
  }

  /// The open editor tabs, in tab order.
  ///
  /// @param open the tabs
  /// @param active the file of the selected tab, which is one of the open tabs, or null
  public record Tabs(List<OpenTab> open, @Nullable String active) {
    /// No tab open.
    public static final Tabs NONE = new Tabs(List.of(), null);

    public Tabs {
      open = List.copyOf(open);
      var selected = active;
      if (selected != null && open.stream().noneMatch(tab -> tab.file().equals(selected))) {
        active = null;
      }
    }
  }

  /// A rectangle on the desktop, in its coordinates, which span every screen.
  public record Bounds(int x, int y, int width, int height) {
    public Bounds {
      if (width < 1 || height < 1) throw new IllegalArgumentException("Invalid bounds");
    }
  }

  /// Where a site's window was and how large, with the screen it was on: the window returns there
  /// only while that screen is.
  ///
  /// @param bounds the window's bounds
  /// @param screen the whole bounds of the screen holding most of the window
  public record Window(Bounds bounds, Bounds screen) {
    public Window {
      if (bounds == null || screen == null) throw new IllegalArgumentException("Invalid window");
    }
  }

  /// What a servers file said about a server, kept so a later change to it is noticed before a
  /// command reaches a world. The two members decide where a command lands and whether Studio can
  /// roll it back. The key is not here and is never kept.
  ///
  /// @param sandbox whether the entry marked the server as a sandbox
  /// @param port the loopback port the entry gave
  public record ServerFacts(boolean sandbox, long port) {
    public ServerFacts {
      if (port < 1 || port > 65535) throw new IllegalArgumentException("a port is 1 to 65535");
    }
  }

  /// The file and the entry go together: a name means nothing without the file that lists it.
  ///
  /// @param facts what the file says of the server now, or null when the caller has not read it
  public SiteState withServers(Path file, String name, @Nullable ServerFacts facts) {
    return new SiteState(
        file.toAbsolutePath().normalize(),
        name,
        facts,
        region,
        regions,
        view,
        layers,
        tabs,
        planned,
        window,
        dates,
        hiddenOverlays);
  }

  /// Another name is another server, so what was known of the old one does not carry over.
  public SiteState withServer(String name) {
    return new SiteState(
        serversFile,
        name,
        name != null && name.equals(server) ? serverFacts : null,
        region,
        regions,
        view,
        layers,
        tabs,
        planned,
        window,
        dates,
        hiddenOverlays);
  }

  public SiteState withRegion(Region chosen) {
    return new SiteState(
        serversFile,
        server,
        serverFacts,
        chosen,
        regions,
        view,
        layers,
        tabs,
        planned,
        window,
        dates,
        hiddenOverlays);
  }

  public SiteState withRegions(Map<String, Region> saved) {
    return new SiteState(
        serversFile,
        server,
        serverFacts,
        region,
        saved,
        view,
        layers,
        tabs,
        planned,
        window,
        dates,
        hiddenOverlays);
  }

  public SiteState withView(@Nullable View shown) {
    return new SiteState(
        serversFile,
        server,
        serverFacts,
        region,
        regions,
        shown,
        layers,
        tabs,
        planned,
        window,
        dates,
        hiddenOverlays);
  }

  public SiteState withLayers(Layers shown) {
    return new SiteState(
        serversFile,
        server,
        serverFacts,
        region,
        regions,
        view,
        shown,
        tabs,
        planned,
        window,
        dates,
        hiddenOverlays);
  }

  public SiteState withTabs(Tabs open) {
    return new SiteState(
        serversFile,
        server,
        serverFacts,
        region,
        regions,
        view,
        layers,
        open,
        planned,
        window,
        dates,
        hiddenOverlays);
  }

  public SiteState withPlanned(@Nullable Planned confirmed) {
    return new SiteState(
        serversFile,
        server,
        serverFacts,
        region,
        regions,
        view,
        layers,
        tabs,
        confirmed,
        window,
        dates,
        hiddenOverlays);
  }

  public SiteState withWindow(@Nullable Window placed) {
    return new SiteState(
        serversFile,
        server,
        serverFacts,
        region,
        regions,
        view,
        layers,
        tabs,
        planned,
        placed,
        dates,
        hiddenOverlays);
  }

  public SiteState withHiddenOverlays(Set<String> hidden) {
    return new SiteState(
        serversFile,
        server,
        serverFacts,
        region,
        regions,
        view,
        layers,
        tabs,
        planned,
        window,
        dates,
        hidden);
  }
}
