package org.assemblyengine.studio.settings;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.contracts.DurableFiles;
import org.assemblyengine.studio.contracts.ServerConfiguration;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lifecycle.SaveQueue;
import org.jspecify.annotations.Nullable;

/// Where one site's remembered state lives: a JSON file in Studio's configuration folder, never in
/// the site.
///
/// The folder is named for the site and keyed by its real path, as a site's checkpoints are, so two
/// routes to one folder share it and two sites with one name do not:
///
/// ```text
/// <root>/<site name>-<key>/state.json
/// ```
///
/// The file has a format number, `format`, which is 1. It is replaced whole through a temporary
/// file and an atomic move, so a crash leaves the old file or the new one.
///
/// Reading is forgiving. A part that is missing, of the wrong type or out of range is left out and
/// the rest is kept, and fields this version does not know are ignored. A file that is not JSON, or
/// has another format number, is read as nothing, and is set aside as `state.json.unreadable`
/// before the next save so a newer Studio's file is not lost. Reading never throws.
///
/// This class writes only inside its folder. Calls block on disk: make them off the event dispatch
/// thread.
public final class SiteStateStore {
  private static final int FORMAT = 1;
  private static final String FILE = "state.json";
  private static final int MAX_NAME = 64;
  private static final int MAX_PATH = 4096;
  private static final double MAX_COORDINATE = 1e9;
  private static final int MAX_MODE = 32;
  private static final SaveQueue WRITES = new SaveQueue("studio-site-state-");
  private static final ConcurrentHashMap<Path, PendingState> PENDING = new ConcurrentHashMap<>();

  // A modal dialog can run another opening before its own notice has been acknowledged.
  private static final Set<Path> SHOWN_NOTICES = ConcurrentHashMap.newKeySet();

  private static final class PendingState {
    final SiteState state;

    PendingState(SiteState state) {
      this.state = state;
    }
  }

  private final Path site;
  private final Path folder;
  private boolean unreadable;

  private SiteStateStore(Path site, Path folder) {
    this.site = site;
    this.folder = folder;
  }

  /// The store of `site` under `root`, such as [StudioPreferences#siteStatesDirectory]. Nothing is
  /// created until a save. A site that cannot be resolved is keyed by its absolute path.
  public static SiteStateStore open(Path root, Path site) {
    Path real;
    try {
      real = site.toRealPath();
    } catch (IOException | RuntimeException unresolved) {
      real = site.toAbsolutePath().normalize();
    }
    return new SiteStateStore(real, root.toAbsolutePath().normalize().resolve(stem(real)));
  }

  /// Queues a captured state without touching disk on the caller's thread.
  public CompletableFuture<Void> queueSave(SiteState state) {
    var path = file();
    var pending = new PendingState(state);
    synchronized (PENDING) {
      PENDING.put(path, pending);
      return WRITES.enqueue(
          path,
          () -> {
            try {
              save(state);
            } finally {
              PENDING.remove(path, pending);
            }
          });
    }
  }

  /// Completes after all earlier queued site state writes.
  public static CompletableFuture<Void> flushWrites() {
    return WRITES.flush();
  }

  /// The real path of the site this store is for.
  public Path site() {
    return site;
  }

  /// The folder this site's state lives in, which need not exist yet.
  public Path directory() {
    return folder;
  }

  /// The file that holds the state, which need not exist yet.
  public Path file() {
    return folder.resolve(FILE);
  }

  /// Keep the notice beside the world’s window state. A new conversion has its own declaration.
  private Path conversionNotice(WorldFormat world) {
    return folder.resolve("converted-" + world.declarationFingerprint().substring(7) + ".seen");
  }

  public boolean needsConversionNotice(WorldFormat world) {
    var marker = conversionNotice(world);
    return !SHOWN_NOTICES.contains(marker)
        && WRITES.forFile(marker).isDone()
        && Files.notExists(marker);
  }

  /// Reserves the notice on the EDT after a successful preview. A second opening may already have
  /// read the unmarked state, so use the same declaration key as the persistent marker.
  public boolean claimConversionNotice(WorldFormat world) {
    return SHOWN_NOTICES.add(conversionNotice(world));
  }

  public void rememberConversionNotice(WorldFormat world) {
    var marker = conversionNotice(world);
    WRITES.enqueue(
        marker,
        () -> {
          Files.createDirectories(folder);
          try {
            Files.createFile(marker);
          } catch (FileAlreadyExistsException shown) {
            // A second Studio may also have shown the notice.
          }
        });
  }

  /// Returns the latest accepted value without waiting for its write, or reads it from disk.
  public SiteState remembered() {
    var pending = PENDING.get(file());
    return pending == null ? load() : pending.state;
  }

  /// What was saved, or [SiteState#empty] when nothing was or none of it can be read.
  public synchronized SiteState load() {
    unreadable = false;
    var file = file();
    if (!Files.isRegularFile(file)) return SiteState.empty();
    Object parsed;
    try {
      parsed = Json.read(file);
    } catch (RuntimeException unparseable) {
      unreadable = true;
      return SiteState.empty();
    }
    if (!(parsed instanceof Map<?, ?> top) || !Long.valueOf(FORMAT).equals(top.get("format"))) {
      unreadable = true;
      return SiteState.empty();
    }
    return new SiteState(
        serversFile(top.get("serversFile")),
        server(top.get("server")),
        serverFacts(top.get("serverSandbox"), top.get("serverPort")),
        region(top.get("region")),
        regions(top.get("regions")),
        view(top.get("view")),
        layers(top.get("layers")),
        tabs(top.get("tabs")),
        planned(top.get("planned")),
        window(top.get("window")),
        dates(top.get("dates")),
        hiddenOverlays(top.get("hiddenOverlays")));
  }

  /// Replaces the saved state. Creates the folder when it is the first save.
  ///
  /// @throws IOException if the file cannot be written; the old one is left as it was
  public synchronized void save(SiteState state) throws IOException {
    Files.createDirectories(folder);
    if (unreadable) {
      // Not the user's choice to lose: the file may be a newer Studio's.
      try {
        Files.move(
            file(), folder.resolve(FILE + ".unreadable"), StandardCopyOption.REPLACE_EXISTING);
      } catch (IOException ignored) {
        // The save below replaces it whole anyway.
      }
      unreadable = false;
    }
    var temporary = Files.createTempFile(folder, "state", ".tmp");
    try {
      Files.writeString(temporary, text(state), StandardCharsets.UTF_8);
      DurableFiles.force(temporary);
      try {
        DurableFiles.replace(temporary, file());
      } catch (AtomicMoveNotSupportedException exception) {
        throw new IOException("Atomic replacement is not supported for " + file(), exception);
      }
    } finally {
      Files.deleteIfExists(temporary);
    }
  }

  // ---- reading ----

  private static SiteState.@Nullable Window window(@Nullable Object value) {
    if (!(value instanceof Map<?, ?> map)) return null;
    var bounds = bounds(map);
    var screen = map.get("screen") instanceof Map<?, ?> shown ? bounds(shown) : null;
    return bounds == null || screen == null ? null : new SiteState.Window(bounds, screen);
  }

  private static SiteState.@Nullable Bounds bounds(Map<?, ?> map) {
    var x = integer(map.get("x"));
    var y = integer(map.get("y"));
    var width = integer(map.get("width"));
    var height = integer(map.get("height"));
    if (x == null || y == null || width == null || height == null) return null;
    try {
      return new SiteState.Bounds(x, y, width, height);
    } catch (IllegalArgumentException invalid) {
      return null;
    }
  }

  private static Set<String> hiddenOverlays(@Nullable Object value) {
    if (!(value instanceof List<?> ids)) return Set.of();
    return ids.stream()
        .filter(id -> id instanceof String text && !text.isBlank() && text.length() <= MAX_PATH)
        .map(String.class::cast)
        .collect(Collectors.toSet());
  }

  private static Map<String, SiteState.Dated> dates(@Nullable Object value) {
    var found = new java.util.LinkedHashMap<String, SiteState.Dated>();
    if (!(value instanceof Map<?, ?> map)) return found;
    for (var entry : map.entrySet()) {
      if (!(entry.getKey() instanceof String id)
          || !(entry.getValue() instanceof Map<?, ?> date)
          || !(date.get("at") instanceof Long at)
          || !(date.get("source") instanceof String source)) continue;
      var receipt = date.get("receipt") instanceof String text ? text : "";
      try {
        found.put(
            id,
            new SiteState.Dated(
                at,
                switch (source) {
                  case "confirmed" -> SiteState.DateSource.CONFIRMED;
                  case "seen" -> SiteState.DateSource.SEEN;
                  default -> throw new IllegalArgumentException(source);
                },
                receipt,
                Boolean.TRUE.equals(date.get("inPlace")),
                date.get("inPlaceManifest") instanceof String version ? version : null));
      } catch (IllegalArgumentException unknown) {
        // A date of a kind this Studio does not know says nothing it can show.
      }
    }
    return found;
  }

  private static SiteState.@Nullable Planned planned(@Nullable Object value) {
    if (!(value instanceof Map<?, ?> map)
        || !(map.get("planId") instanceof String id)
        || (map.containsKey("designFingerprint")
            && !(map.get("designFingerprint") instanceof String))
        || (map.containsKey("manifestFingerprint")
            && !(map.get("manifestFingerprint") instanceof String))
        || !(map.get("createdAt") instanceof Long time)) return null;
    try {
      var confirmation =
          new SiteState.Planned(
              id,
              (String) map.get("designFingerprint"),
              time,
              map.get("snapshot") instanceof String snapshot ? snapshot : null,
              map.get("registry") instanceof String registry ? registry : null,
              (String) map.get("manifestFingerprint"));
      return plannedStages(confirmation, map);
    } catch (IllegalArgumentException invalid) {
      return null;
    }
  }

  private static SiteState.Planned plannedStages(SiteState.Planned confirmation, Map<?, ?> fields) {
    if (!fields.containsKey("stageLimit")) return confirmation;
    try {
      if (fields.get("stageLimit") instanceof Long limit)
        return confirmation.withStage(
            new SiteState.StageChoice(Math.toIntExact(limit)),
            stageVariants(fields.get("alternatives")));
    } catch (ArithmeticException | IllegalArgumentException invalid) {
      // An invalid choice cannot turn into stage evidence after another read of the plan.
    }
    return confirmation.withStage(SiteState.StageChoice.UNKNOWN, List.of());
  }

  private static List<SiteState.StageVariant> stageVariants(@Nullable Object value) {
    if (!(value instanceof List<?> entries)) return List.of();
    var variants = new ArrayList<SiteState.StageVariant>();
    for (var entry :
        entries.subList(0, Math.min(entries.size(), SiteState.Planned.MAX_ALTERNATIVES))) {
      if (!(entry instanceof Map<?, ?> fields)
          || !(fields.get("planId") instanceof String id)
          || !(fields.get("manifestFingerprint") instanceof String version)
          || !(fields.get("createdAt") instanceof Long createdAt)
          || !(fields.get("stageLimit") instanceof Long limit)) continue;
      try {
        variants.add(new SiteState.StageVariant(id, version, createdAt, Math.toIntExact(limit)));
      } catch (ArithmeticException | IllegalArgumentException invalid) {
        // Other choices still have their own evidence.
      }
    }
    return List.copyOf(variants);
  }

  /// Only an absolute path is kept: a relative one would mean a different file in each folder
  /// Studio happened to start in.
  private static @Nullable Path serversFile(@Nullable Object value) {
    if (!(value instanceof String text) || text.isBlank() || text.length() > MAX_PATH) return null;
    try {
      var path = Path.of(text);
      return path.isAbsolute() ? path.normalize() : null;
    } catch (InvalidPathException invalid) {
      return null;
    }
  }

  /// Both or neither: half of what a server was cannot be compared with what it is.
  private static SiteState.@Nullable ServerFacts serverFacts(
      @Nullable Object sandbox, @Nullable Object port) {
    if (!(sandbox instanceof Boolean marked) || !(port instanceof Long number)) return null;
    try {
      return new SiteState.ServerFacts(marked, number);
    } catch (IllegalArgumentException invalid) {
      return null;
    }
  }

  private static @Nullable String server(@Nullable Object value) {
    return value instanceof String name && ServerConfiguration.validName(name) ? name : null;
  }

  private static SiteState.@Nullable Region region(@Nullable Object value) {
    if (!(value instanceof Map<?, ?> map)) return null;
    var dimension = map.get("dimension");
    var chunkX = integer(map.get("chunkX"));
    var chunkZ = integer(map.get("chunkZ"));
    var countX = integer(map.get("countX"));
    var countZ = integer(map.get("countZ"));
    if (!(dimension instanceof String name)
        || name.length() > 256
        || chunkX == null
        || chunkZ == null
        || countX == null
        || countZ == null) {
      return null;
    }
    try {
      return new SiteState.Region(name, chunkX, chunkZ, countX, countZ);
    } catch (IllegalArgumentException invalid) {
      return null;
    }
  }

  private static Map<String, SiteState.Region> regions(@Nullable Object value) {
    var saved = new LinkedHashMap<String, SiteState.Region>();
    if (!(value instanceof Map<?, ?> map)) return saved;
    for (var entry : map.entrySet()) {
      if (saved.size() >= SiteState.MAX_REGIONS) break;
      if (!(entry.getKey() instanceof String name) || !plainName(name)) continue;
      var region = region(entry.getValue());
      if (region != null) saved.put(name, region);
    }
    return saved;
  }

  private static boolean plainName(String name) {
    return !name.isBlank()
        && name.length() <= MAX_NAME
        && name.chars().noneMatch(Character::isISOControl);
  }

  private static SiteState.@Nullable View view(@Nullable Object value) {
    if (!(value instanceof Map<?, ?> map)) return null;
    if (!(map.get("mode") instanceof String mode) || mode.isBlank() || mode.length() > MAX_MODE) {
      return null;
    }
    // A view whose camera is unreadable is still a view: it frames the world as a new window does.
    // The same goes for each of the two options.
    boolean seeThrough = Boolean.TRUE.equals(map.get("seeThrough"));
    var cut = integer(map.get("cutHeight"));
    return new SiteState.View(
        camera(map.get("camera")),
        integer(map.get("framingGeneration")),
        mode,
        seeThrough,
        cut,
        slice(map.get("top")),
        slice(map.get("side")),
        selection(map.get("selection")),
        cutBox(map.get("cutRegion")),
        elementName(map.get("seeThroughElement")));
  }

  private static @Nullable String elementName(@Nullable Object value) {
    return value instanceof String name && plainName(name) ? name : null;
  }

  private static SiteState.@Nullable CutBox cutBox(@Nullable Object value) {
    if (!(value instanceof Map<?, ?> map) || !(map.get("active") instanceof String active))
      return null;
    return new SiteState.CutBox(
        integer(map.get("minX")),
        integer(map.get("maxX")),
        integer(map.get("minY")),
        integer(map.get("maxY")),
        integer(map.get("minZ")),
        integer(map.get("maxZ")),
        active);
  }

  private static Map<String, Object> cutBox(SiteState.CutBox box) {
    var map = new LinkedHashMap<String, Object>();
    putBound(map, "minX", box.minX());
    putBound(map, "maxX", box.maxX());
    putBound(map, "minY", box.minY());
    putBound(map, "maxY", box.maxY());
    putBound(map, "minZ", box.minZ());
    putBound(map, "maxZ", box.maxZ());
    map.put("active", box.active());
    return map;
  }

  private static void putBound(Map<String, Object> map, String key, @Nullable Integer bound) {
    if (bound != null) map.put(key, (long) bound);
  }

  private static SiteState.@Nullable Slice slice(@Nullable Object value) {
    if (!(value instanceof Map<?, ?> map)) return null;
    var at = integer(map.get("at"));
    return at == null ? null : new SiteState.Slice(at, sliceFrame(map.get("frame")));
  }

  private static SiteState.@Nullable SliceFrame sliceFrame(@Nullable Object value) {
    if (!(value instanceof Map<?, ?> map)
        || !(map.get("bounds") instanceof List<?> bounds)
        || bounds.size() != 6) return null;
    var coordinates = new long[6];
    for (int axis = 0; axis < coordinates.length; axis++) {
      if (!(bounds.get(axis) instanceof Long block)
          || block < 2L * Integer.MIN_VALUE
          || block > 2L * Integer.MAX_VALUE) return null;
      coordinates[axis] = block;
    }
    var zoom = number(map.get("zoom"));
    var panX = number(map.get("panX"));
    var panY = number(map.get("panY"));
    var inset = integer(map.get("bottomInset"));
    if (zoom == null || panX == null || panY == null || inset == null) return null;
    try {
      return new SiteState.SliceFrame(
          coordinates[0],
          coordinates[1],
          coordinates[2],
          coordinates[3],
          coordinates[4],
          coordinates[5],
          Boolean.TRUE.equals(map.get("centered")),
          zoom,
          panX,
          panY,
          inset);
    } catch (IllegalArgumentException invalid) {
      return null;
    }
  }

  private static SiteState.@Nullable Selection selection(@Nullable Object value) {
    if (!(value instanceof Map<?, ?> map)
        || !(map.get("file") instanceof String file)
        || !(map.get("element") instanceof String element)) return null;
    var row = integer(map.get("row"));
    try {
      return new SiteState.Selection(
          file,
          element,
          map.get("member") instanceof String member ? member : null,
          row == null ? -1 : row,
          map.get("field") instanceof String field ? field : null);
    } catch (IllegalArgumentException invalid) {
      return null;
    }
  }

  private static SiteState.@Nullable Camera camera(@Nullable Object value) {
    if (!(value instanceof Map<?, ?> map)) return null;
    var numbers = new double[6];
    var keys = new String[] {"x", "y", "z", "yaw", "pitch", "distance"};
    for (int i = 0; i < keys.length; i++) {
      var number = number(map.get(keys[i]));
      if (number == null) return null;
      numbers[i] = number;
    }
    return new SiteState.Camera(
        numbers[0], numbers[1], numbers[2], numbers[3], numbers[4], numbers[5]);
  }

  private static SiteState.Layers layers(@Nullable Object value) {
    if (!(value instanceof Map<?, ?> map)) return SiteState.Layers.ALL;
    // A layer missing or malformed is shown, as it is in a new window.
    return new SiteState.Layers(
        !Boolean.FALSE.equals(map.get("world")),
        !Boolean.FALSE.equals(map.get("design")),
        !Boolean.FALSE.equals(map.get("plan")),
        !Boolean.FALSE.equals(map.get("findings")),
        !Boolean.FALSE.equals(map.get("review")));
  }

  private static SiteState.Tabs tabs(@Nullable Object value) {
    if (!(value instanceof Map<?, ?> map) || !(map.get("open") instanceof List<?> list)) {
      return SiteState.Tabs.NONE;
    }
    var open = new ArrayList<SiteState.OpenTab>();
    for (var item : list) {
      if (open.size() >= SiteState.MAX_TABS) break;
      if (!(item instanceof Map<?, ?> tab) || !(tab.get("file") instanceof String file)) continue;
      var line = integer(tab.get("line"));
      var column = integer(tab.get("column"));
      try {
        var opened =
            new SiteState.OpenTab(file, line == null ? 1 : line, column == null ? 1 : column);
        if (open.stream().noneMatch(seen -> seen.file().equals(opened.file()))) open.add(opened);
      } catch (IllegalArgumentException invalid) {
        // One tab that cannot be restored does not cost the others.
      }
    }
    return new SiteState.Tabs(open, map.get("active") instanceof String active ? active : null);
  }

  private static @Nullable Integer integer(@Nullable Object value) {
    return value instanceof Long number
            && number >= Integer.MIN_VALUE
            && number <= Integer.MAX_VALUE
        ? Integer.valueOf(number.intValue())
        : null;
  }

  private static @Nullable Double number(@Nullable Object value) {
    double number;
    if (value instanceof Long whole) number = whole;
    else if (value instanceof BigDecimal decimal) number = decimal.doubleValue();
    else return null;
    return Double.isFinite(number) && Math.abs(number) <= MAX_COORDINATE ? number : null;
  }

  /// Layouts may carry a camera and layer visibility, never the selected document or destination.
  public static Map<String, Object> layoutView(SiteState state) {
    return viewFields(state, false);
  }

  public static SiteState readLayoutView(Map<String, @Nullable Object> fields) {
    return SiteState.empty()
        .withView(view(fields.get("view")))
        .withLayers(layers(fields.get("layers")));
  }

  private static Map<String, Object> viewFields(SiteState state, boolean includeSelection) {
    var top = new LinkedHashMap<String, Object>();
    var view = state.view();
    if (view != null) {
      var map = new LinkedHashMap<String, Object>();
      var camera = view.camera();
      if (camera != null) {
        var eye = new LinkedHashMap<String, Object>();
        eye.put("x", camera.x());
        eye.put("y", camera.y());
        eye.put("z", camera.z());
        eye.put("yaw", camera.yaw());
        eye.put("pitch", camera.pitch());
        eye.put("distance", camera.distance());
        map.put("camera", eye);
        if (view.framingGeneration() != null) {
          map.put("framingGeneration", (long) view.framingGeneration());
        }
      }
      map.put("mode", view.mode());
      map.put("seeThrough", view.seeThrough());
      if (view.seeThroughElement() != null) map.put("seeThroughElement", view.seeThroughElement());
      if (view.cutHeight() != null) map.put("cutHeight", (long) view.cutHeight());
      if (view.cutRegion() != null) map.put("cutRegion", cutBox(view.cutRegion()));
      if (view.top() != null) map.put("top", slice(view.top()));
      if (view.side() != null) map.put("side", slice(view.side()));
      if (includeSelection && view.selection() != null) {
        var selection = view.selection();
        var selected = new LinkedHashMap<String, Object>();
        selected.put("file", selection.file());
        selected.put("element", selection.element());
        if (selection.member() != null) selected.put("member", selection.member());
        if (selection.row() >= 0) selected.put("row", (long) selection.row());
        if (selection.field() != null) selected.put("field", selection.field());
        map.put("selection", selected);
      }
      top.put("view", map);
    }
    var layers = state.layers();
    var shown = new LinkedHashMap<String, Object>();
    shown.put("world", layers.world());
    shown.put("design", layers.design());
    shown.put("plan", layers.plan());
    shown.put("findings", layers.findings());
    shown.put("review", layers.review());
    top.put("layers", shown);
    return top;
  }

  // ---- writing ----

  private String text(SiteState state) {
    var top = new LinkedHashMap<String, Object>();
    top.put("format", (long) FORMAT);
    // For a person looking in the folder; the folder's name is the key.
    top.put("site", site.toString());
    if (state.serversFile() != null) top.put("serversFile", state.serversFile().toString());
    if (state.server() != null) top.put("server", state.server());
    if (state.serverFacts() != null) {
      top.put("serverSandbox", state.serverFacts().sandbox());
      top.put("serverPort", state.serverFacts().port());
    }
    if (state.region() != null) top.put("region", region(state.region()));
    if (!state.regions().isEmpty()) {
      var saved = new LinkedHashMap<String, Object>();
      state.regions().forEach((name, region) -> saved.put(name, region(region)));
      top.put("regions", saved);
    }
    top.putAll(viewFields(state, true));
    top.put("tabs", tabFields(state.tabs()));
    if (state.planned() != null) top.put("planned", plannedFields(state.planned()));
    if (!state.dates().isEmpty()) top.put("dates", dateFields(state.dates()));
    if (!state.hiddenOverlays().isEmpty())
      top.put("hiddenOverlays", List.copyOf(state.hiddenOverlays()));
    if (state.window() != null) {
      var window = bounds(state.window().bounds());
      window.put("screen", bounds(state.window().screen()));
      top.put("window", window);
    }
    var out = new StringBuilder();
    write(out, top, 0);
    return out.append('\n').toString();
  }

  private static Map<String, Object> dateFields(Map<String, SiteState.Dated> dates) {
    var fields = new LinkedHashMap<String, Object>();
    dates.forEach((id, date) -> {
      var saved = new LinkedHashMap<String, Object>();
      saved.put("at", date.at());
      saved.put("source", date.source() == SiteState.DateSource.CONFIRMED ? "confirmed" : "seen");
      if (!date.receipt().isEmpty()) saved.put("receipt", date.receipt());
      if (date.inPlace()) saved.put("inPlace", true);
      if (date.inPlaceManifest() != null) saved.put("inPlaceManifest", date.inPlaceManifest());
      fields.put(id, saved);
    });
    return fields;
  }

  private static Map<String, Object> plannedFields(SiteState.Planned planned) {
    var saved = new LinkedHashMap<String, Object>();
    saved.put("planId", planned.planId());
    if (planned.designFingerprint() != null)
      saved.put("designFingerprint", planned.designFingerprint());
    saved.put("createdAt", planned.createdAt());
    if (planned.snapshot() != null) saved.put("snapshot", planned.snapshot());
    if (planned.registry() != null) saved.put("registry", planned.registry());
    if (planned.manifestFingerprint() != null)
      saved.put("manifestFingerprint", planned.manifestFingerprint());
    if (planned.stageChoice() != null)
      saved.put(
          "stageLimit",
          planned.stageLimit() == null ? "unknown" : planned.stageLimit().longValue());
    if (!planned.alternatives().isEmpty())
      saved.put(
          "alternatives",
          planned.alternatives().stream().map(SiteStateStore::stageFields).toList());
    return saved;
  }

  private static Map<String, Object> stageFields(SiteState.StageVariant choice) {
    var saved = new LinkedHashMap<String, Object>();
    saved.put("planId", choice.planId());
    saved.put("manifestFingerprint", choice.manifestFingerprint());
    saved.put("createdAt", choice.createdAt());
    saved.put("stageLimit", (long) choice.stageLimit());
    return saved;
  }

  private static Map<String, Object> tabFields(SiteState.Tabs state) {
    var open = new ArrayList<Map<String, Object>>();
    for (var tab : state.open()) {
      var entry = new LinkedHashMap<String, Object>();
      entry.put("file", tab.file());
      entry.put("line", (long) tab.line());
      entry.put("column", (long) tab.column());
      open.add(entry);
    }
    var tabs = new LinkedHashMap<String, Object>();
    tabs.put("open", open);
    if (state.active() != null) tabs.put("active", state.active());
    return tabs;
  }

  private static Map<String, Object> slice(SiteState.Slice slice) {
    var frame = slice.frame();
    if (frame == null) return Map.of("at", (long) slice.at());
    return Map.of(
        "at",
        (long) slice.at(),
        "frame",
        Map.of(
            "bounds",
                List.of(
                    frame.minX(),
                    frame.maxX(),
                    frame.minY(),
                    frame.maxY(),
                    frame.minZ(),
                    frame.maxZ()),
            "centered", frame.centered(),
            "zoom", frame.zoom(),
            "panX", frame.panX(),
            "panY", frame.panY(),
            "bottomInset", (long) frame.bottomInset()));
  }

  private static Map<String, Object> bounds(SiteState.Bounds bounds) {
    var map = new LinkedHashMap<String, Object>();
    map.put("x", (long) bounds.x());
    map.put("y", (long) bounds.y());
    map.put("width", (long) bounds.width());
    map.put("height", (long) bounds.height());
    return map;
  }

  private static Map<String, Object> region(SiteState.Region region) {
    var map = new LinkedHashMap<String, Object>();
    map.put("dimension", region.dimension());
    map.put("chunkX", (long) region.chunkX());
    map.put("chunkZ", (long) region.chunkZ());
    map.put("countX", (long) region.countX());
    map.put("countZ", (long) region.countZ());
    return map;
  }

  private static void write(StringBuilder out, Object value, int depth) {
    switch (value) {
      case Map<?, ?> map -> {
        if (map.isEmpty()) {
          out.append("{}");
          return;
        }
        out.append("{\n");
        int index = 0;
        for (var entry : map.entrySet()) {
          indent(out, depth + 1);
          string(out, String.valueOf(entry.getKey()));
          out.append(": ");
          write(out, entry.getValue(), depth + 1);
          out.append(++index < map.size() ? ",\n" : "\n");
        }
        indent(out, depth);
        out.append('}');
      }
      case List<?> list -> {
        if (list.isEmpty()) {
          out.append("[]");
          return;
        }
        out.append("[\n");
        for (int index = 0; index < list.size(); index++) {
          indent(out, depth + 1);
          write(out, list.get(index), depth + 1);
          out.append(index + 1 < list.size() ? ",\n" : "\n");
        }
        indent(out, depth);
        out.append(']');
      }
      case String text -> string(out, text);
      case Boolean flag -> out.append(flag);
      case Long whole -> out.append(whole);
      // The shortest text that reads back as the same double, spelled without an exponent.
      case Double decimal -> out.append(BigDecimal.valueOf(decimal).toPlainString());
      default -> throw new IllegalArgumentException("not a JSON value: " + value);
    }
  }

  private static void indent(StringBuilder out, int depth) {
    out.append("  ".repeat(depth));
  }

  private static void string(StringBuilder out, String text) {
    out.append('"');
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      switch (c) {
        case '"' -> out.append("\\\"");
        case '\\' -> out.append("\\\\");
        case '\n' -> out.append("\\n");
        case '\r' -> out.append("\\r");
        case '\t' -> out.append("\\t");
        default -> {
          if (c < 0x20) out.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
          else out.append(c);
        }
      }
    }
    out.append('"');
  }

  /// The folder name for a site: its name, as far as it is readable, and a hash of its real path.
  static String stem(Path real) {
    var last = real.getFileName();
    var name =
        (last == null ? "site" : last.toString())
            .toLowerCase(Locale.ROOT)
            .replaceAll("[^a-z0-9]+", "-")
            .replaceAll("^-|-$", "");
    try {
      var digest =
          MessageDigest.getInstance("SHA-256")
              .digest(real.toString().getBytes(StandardCharsets.UTF_8));
      return (name.isEmpty() ? "site" : name) + "-" + HexFormat.of().formatHex(digest, 0, 16);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is part of every Java runtime", e);
    }
  }

  @Override
  public String toString() {
    return "SiteStateStore[" + site + "]";
  }
}
