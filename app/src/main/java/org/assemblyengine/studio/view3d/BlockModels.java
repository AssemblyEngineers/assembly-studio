package org.assemblyengine.studio.view3d;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.serve.SceneTile;
import org.jspecify.annotations.Nullable;

/// The faces of block states, read from the block state and model files of an asset archive.
///
/// The engine draws the design of its current compile only. A review also needs the blocks of a
/// checkpoint, which it knows by name and properties, so this follows the engine's steps for them:
/// the block state file chooses models, a model's `parent` chain gives its elements and textures,
/// and each face of an element is one quad. A block with no such model, as a chest, is a plain
/// cube, and so is every block while there is no archive. Water and lava have no drawing here.
///
/// The colors the game takes from a biome are those of the plains, since a design cell does not say
/// its biome.
///
/// Reads the archive on the calling thread. Safe from any thread.
final class BlockModels {
  private static final int MAX_ENTRY_BYTES = 4 * 1024 * 1024;
  private static final int MAX_PARENTS = 64;
  private static final int GRASS = 0x91BD59;
  private static final int FOLIAGE = 0x77AB2F;
  private static final Map<String, Integer> COLORS =
      Map.ofEntries(
          Map.entry("minecraft:grass_block", GRASS),
          Map.entry("minecraft:grass", GRASS),
          Map.entry("minecraft:short_grass", GRASS),
          Map.entry("minecraft:fern", GRASS),
          Map.entry("minecraft:tall_grass", GRASS),
          Map.entry("minecraft:large_fern", GRASS),
          Map.entry("minecraft:potted_fern", GRASS),
          Map.entry("minecraft:sugar_cane", GRASS),
          Map.entry("minecraft:oak_leaves", FOLIAGE),
          Map.entry("minecraft:jungle_leaves", FOLIAGE),
          Map.entry("minecraft:acacia_leaves", FOLIAGE),
          Map.entry("minecraft:dark_oak_leaves", FOLIAGE),
          Map.entry("minecraft:mangrove_leaves", FOLIAGE),
          Map.entry("minecraft:vine", FOLIAGE),
          Map.entry("minecraft:spruce_leaves", 0x619961),
          Map.entry("minecraft:birch_leaves", 0x80A755),
          Map.entry("minecraft:lily_pad", 0x208030),
          // Unpowered wire, as a design places it.
          Map.entry("minecraft:redstone_wire", 0x4C0000));
  private static final int NO_COLOR = -1;
  // The engine's color for a cube with no model, which the renderer shows as a neutral gray.
  static final int NO_MODEL = 0xFF00FF;
  private static final Set<String> LIQUIDS =
      Set.of("minecraft:water", "minecraft:lava", "minecraft:bubble_column");
  private static final Drawing CUBE =
      new Drawing(
          Arrays.stream(BlockSide.values()).map(BlockFace::plain).toList(),
          NO_MODEL,
          Arrays.stream(BlockSide.values()).mapToInt(BlockSide::bit).sum());

  /// A block and its properties.
  record State(String block, Map<String, String> properties) {}

  /// How a state is drawn.
  ///
  /// @param color the color of the faces that take one, or -1 for none
  /// @param hides the sides of the cell an opaque face covers, as [BlockSide#bit]s
  record Drawing(List<BlockFace> faces, int color, int hides) {
    boolean hides(BlockSide side) {
      return (hides & side.bit()) != 0;
    }
  }

  private final Optional<Path> archive;
  // A state with no drawing is kept as empty, so it is looked up once.
  private final Map<State, Optional<Drawing>> known = new HashMap<>();

  BlockModels(Optional<Path> archive) {
    this.archive = archive;
  }

  /// The plain cube of a block with no model, in `color` in place of the engine's gray.
  static Drawing cube(int color) {
    return new Drawing(CUBE.faces(), color, CUBE.hides());
  }

  /// Whether a drawing is the plain cube that stands for a block with no model.
  static boolean isCube(Drawing drawing) {
    return drawing.faces() == CUBE.faces();
  }

  /// The drawings of the states that have one, by state. `atlas` is given their textures.
  synchronized Map<State, Drawing> drawings(Collection<State> states, AtlasBuilder atlas) {
    var fresh = new HashSet<>(states);
    fresh.removeAll(known.keySet());
    if (!fresh.isEmpty()) read(fresh, atlas);
    var found = new HashMap<State, Drawing>();
    // Reading put every state, with a drawing or without one.
    for (var state : states)
      Objects.requireNonNull(known.get(state)).ifPresent(drawing -> found.put(state, drawing));
    return found;
  }

  private void read(Collection<State> states, AtlasBuilder atlas) {
    var faces = new HashMap<State, List<BlockFace>>();
    if (archive.isPresent()) {
      try {
        SceneTile.requireRegularFile(archive.get());
        try (var zip = new ZipFile(archive.get().toFile())) {
          var files = new Files(zip);
          for (var state : states) faces.put(state, faces(files, state));
        }
      } catch (IOException unreadable) {
        // The blocks are plain cubes, as they are with no archive.
        faces.clear();
      }
    }
    for (var state : states)
      known.put(state, drawing(state, faces.getOrDefault(state, List.of()), atlas));
  }

  private static Optional<Drawing> drawing(State state, List<BlockFace> faces, AtlasBuilder atlas) {
    if (LIQUIDS.contains(state.block())) return Optional.empty();
    if (faces.isEmpty()) return Optional.of(CUBE);
    int[] slots = atlas.slots(faces.stream().map(BlockFace::texture).toList());
    int hides = 0;
    for (int i = 0; i < faces.size(); i++)
      for (var side : BlockSide.values())
        if (faces.get(i).covers(side) && atlas.hides(slots[i])) hides |= side.bit();
    int color = COLORS.getOrDefault(state.block(), NO_COLOR);
    return Optional.of(new Drawing(List.copyOf(faces), color, hides));
  }

  /// The faces of every model the state's file chooses, or none when any of them cannot be read.
  private static List<BlockFace> faces(Files files, State state) {
    try {
      var faces = new ArrayList<BlockFace>();
      var file = files.json("blockstates", state.block());
      if (file == null) return List.of();
      for (var choice : BlockStateFile.choose(file, state.properties())) {
        var model = files.model(choice.model());
        if (model == null) return List.of();
        for (var item : model.elements())
          addFaces(faces, files, model, Json.object(Objects.requireNonNull(item)), choice);
      }
      return faces;
    } catch (IOException | RuntimeException unlike) {
      // A file of another shape gives no model.
      return List.of();
    }
  }

  private static void addFaces(
      List<BlockFace> into,
      Files files,
      Model model,
      Map<String, @Nullable Object> element,
      BlockStateFile.Choice choice)
      throws IOException {
    var faces = Json.object(Objects.requireNonNull(element.get("faces")));
    for (var side : BlockSide.values()) {
      if (!(faces.get(side.name().toLowerCase(Locale.ROOT)) instanceof Map<?, ?> found)) continue;
      var face = Json.object(found);
      var texture = model.texture((String) Objects.requireNonNull(face.get("texture")));
      if (!files.has("textures", texture, ".png"))
        throw new IOException("The archive lacks the texture " + texture);
      into.add(BlockFace.of(side, element, face, texture, choice));
    }
  }

  /// A model's elements and the textures its chain of parents names.
  private record Model(List<@Nullable Object> elements, Map<String, @Nullable Object> textures) {
    /// The texture a face names, following `#name` until it is no variable.
    String texture(String reference) throws IOException {
      var current = reference;
      for (int step = 0; current.startsWith("#"); step++) {
        if (step > textures.size() || !(textures.get(current.substring(1)) instanceof String next))
          throw new IOException("The model names no texture for " + reference);
        current = next;
      }
      return located(current);
    }
  }

  private static String located(String name) {
    return name.indexOf(':') < 0 ? "minecraft:" + name : name;
  }

  /// The files of an open archive, each read once.
  private static final class Files {
    private final ZipFile zip;
    private final Map<String, @Nullable Object> read = new HashMap<>();

    Files(ZipFile zip) {
      this.zip = zip;
    }

    private @Nullable ZipEntry entry(String kind, String name, String extension) {
      var located = located(name);
      int colon = located.indexOf(':');
      return zip.getEntry(
          "assets/"
              + located.substring(0, colon)
              + "/"
              + kind
              + "/"
              + located.substring(colon + 1)
              + extension);
    }

    boolean has(String kind, String name, String extension) {
      return entry(kind, name, extension) != null;
    }

    /// The file's value, or null when the archive has none.
    @Nullable Object json(String kind, String name) throws IOException {
      var entry = entry(kind, name, ".json");
      if (entry == null) return null;
      var known = read.get(entry.getName());
      if (known != null) return known;
      try (var in = zip.getInputStream(entry)) {
        var bytes = in.readNBytes(MAX_ENTRY_BYTES + 1);
        if (bytes.length > MAX_ENTRY_BYTES) throw new IOException("Too large: " + entry.getName());
        var value = Json.parse(new String(bytes, StandardCharsets.UTF_8));
        read.put(entry.getName(), value);
        return value;
      }
    }

    /// The model with the nearest elements and textures up its parents, or null when no model of
    /// the chain has elements.
    @Nullable Model model(String name) throws IOException {
      List<@Nullable Object> elements = null;
      var textures = new HashMap<String, @Nullable Object>();
      var next = name;
      for (int step = 0; next != null && !next.isEmpty() && step < MAX_PARENTS; step++) {
        var file = json("models", next);
        if (file == null) break;
        var model = Json.object(file);
        if (elements == null && model.get("elements") instanceof List<?> found)
          elements = Json.array(found);
        if (model.get("textures") instanceof Map<?, ?> named)
          Json.object(named).forEach(textures::putIfAbsent);
        next = (String) model.get("parent");
      }
      return elements == null || elements.isEmpty() ? null : new Model(elements, textures);
    }
  }
}
