package org.assemblyengine.studio.view3d;

import java.awt.Color;
import java.awt.Component;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javax.imageio.ImageIO;
import org.assemblyengine.studio.lsp.LanguageServer;

/// A scene with a small asset archive and a block list for previews of kits. The textures are drawn
/// here and the models are the shapes of a full block and a wall, so nothing is taken from a game.
public final class KitPreviewFixtures {
  private static final int SIZE = 16;
  private static final int BRICK_HIGH = 8;

  private KitPreviewFixtures() {}

  /// Writes `assets.zip` under `folder`, with smooth stone, stone bricks and a stone brick wall.
  public static Path archive(Path folder) {
    var files = new LinkedHashMap<String, byte[]>();
    texture(files, "smooth_stone", smoothStone());
    texture(files, "stone_bricks", stoneBricks());
    cube(files, "smooth_stone");
    cube(files, "stone_bricks");
    wall(files, "stone_brick_wall", "stone_bricks");
    var archive = folder.resolve("assets.zip");
    try (var zip = new ZipOutputStream(Files.newOutputStream(archive))) {
      for (var file : files.entrySet()) {
        zip.putNextEntry(new ZipEntry(file.getKey()));
        zip.write(file.getValue());
        zip.closeEntry();
      }
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    }
    return archive;
  }

  /// Writes a block list under `folder` with smooth stone and a wall with the defaults of the game.
  public static Path blockList(Path folder) {
    return write(
        folder.resolve("blocks.json"),
        """
        {"blocks":{"minecraft:smooth_stone":{"states":{"default":{}}},\
        "minecraft:stone_brick_wall":{"states":{"default":\
        {"up":"true","north":"none","east":"none","south":"none","west":"none"}}}}}
        """);
  }

  /// Writes a block list under `folder` made before the wall, with smooth stone only.
  public static Path blockListWithoutWall(Path folder) {
    return write(
        folder.resolve("older-blocks.json"),
        """
        {"blocks":{"minecraft:smooth_stone":{"states":{"default":{}}}}}
        """);
  }

  private static Path write(Path file, String text) {
    try {
      return Files.writeString(file, text);
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    }
  }

  /// Another reader of an archive's textures. Every reader of one archive names it the same.
  static AtlasBuilder reader(Path archive) {
    try {
      return new AtlasBuilder("kit-fixture-" + archive, Optional.of(archive));
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    }
  }

  /// A scene that draws nothing and has the textures of an archive.
  public static final class Scene implements SceneSource {
    private final List<Runnable> listeners = new ArrayList<>();
    private BlockMeshes blocks;

    /// @param archive the asset archive, or null for a scene with no textures yet
    public Scene(Path archive) {
      textures(archive);
    }

    /// Takes the textures of another archive and tells whoever listens.
    public void textures(Path archive) {
      textures(archive == null ? null : reader(archive));
    }

    /// Takes the textures of `reader`, as a world loaded again does, and tells whoever listens.
    void textures(AtlasBuilder reader) {
      blocks = reader == null ? null : reader.blocks();
      List.copyOf(listeners).forEach(Runnable::run);
    }

    public int listening() {
      return listeners.size();
    }

    @Override
    public TextureAtlas atlas() {
      return null;
    }

    @Override
    public List<TileMesh> meshes() {
      return List.of();
    }

    @Override
    public BlockMeshes blocks() {
      return blocks;
    }

    @Override
    public void onChange(Runnable listener) {
      listeners.add(listener);
    }

    @Override
    public void removeChangeListener(Runnable listener) {
      listeners.remove(listener);
    }
  }

  /// A connection that answers `ae/workspace/section` with `rows`, as from a checked compile, and
  /// is asked nothing else.
  public static LanguageServer answering(List<List<Map<String, Object>>> rows) {
    var result = new LinkedHashMap<String, Object>();
    result.put("snapshot", "fixture-compile");
    result.put("rows", rows);
    return connection(CompletableFuture.completedFuture(result));
  }

  /// A connection that refuses every request with `refusal` and is asked nothing else.
  public static LanguageServer refusing(Exception refusal) {
    return connection(CompletableFuture.failedFuture(refusal));
  }

  private static LanguageServer connection(CompletableFuture<Object> reply) {
    return (LanguageServer)
        Proxy.newProxyInstance(
            LanguageServer.class.getClassLoader(),
            new Class<?>[] {LanguageServer.class},
            (proxy, method, arguments) ->
                switch (method.getName()) {
                  case "connectionGeneration" -> 1L;
                  case "state" -> LanguageServer.State.READY;
                  case "request" -> reply;
                  default -> {
                    // The rest of what a preview reads has an answer of having none.
                    if (method.isDefault())
                      yield InvocationHandler.invokeDefault(proxy, method, arguments);
                    throw new UnsupportedOperationException(method.getName());
                  }
                });
  }

  /// Whether a preview shows its latest blocks.
  public static boolean settled(Component preview) {
    try {
      return preview instanceof KitPreviewCanvas canvas && canvas.settled();
    } catch (InterruptedException stopped) {
      Thread.currentThread().interrupt();
      return false;
    }
  }

  /// What a preview was last asked to draw.
  public static KitPreviewCanvas.Bay bay(Component preview) {
    return ((KitPreviewCanvas) preview).wanted();
  }

  /// Where a preview looks from, for a test to tell that it turned.
  public static Object view(Component preview) {
    return ((KitPreviewCanvas) preview).view();
  }

  /// Ends a preview as a graphics failure does.
  public static void failGraphics(Component preview) {
    ((KitPreviewCanvas) preview).fail(new IllegalStateException("no OpenGL 4.1 here"));
  }

  private static BufferedImage smoothStone() {
    var image = new BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_ARGB);
    var g = image.createGraphics();
    fill(g, new Color(150, 150, 150), 0, 0, SIZE, SIZE);
    fill(g, new Color(170, 170, 170), 1, 1, SIZE - 2, SIZE - 2);
    g.dispose();
    return image;
  }

  private static BufferedImage stoneBricks() {
    var image = new BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_ARGB);
    var g = image.createGraphics();
    fill(g, new Color(80, 80, 80), 0, 0, SIZE, SIZE);
    var brick = new Color(125, 125, 125);
    for (int row = 0; row < SIZE / BRICK_HIGH; row++) {
      // Each course is offset by half a brick from the one above.
      int shift = row % 2 * BRICK_HIGH;
      for (int x = shift - SIZE; x < SIZE; x += SIZE)
        fill(g, brick, x, row * BRICK_HIGH, SIZE - 1, BRICK_HIGH - 1);
    }
    g.dispose();
    return image;
  }

  private static void fill(Graphics2D g, Color color, int x, int y, int width, int height) {
    g.setColor(color);
    g.fillRect(x, y, width, height);
  }

  private static void texture(Map<String, byte[]> files, String name, BufferedImage image) {
    var bytes = new ByteArrayOutputStream();
    try {
      ImageIO.write(image, "png", bytes);
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    }
    files.put("assets/minecraft/textures/block/" + name + ".png", bytes.toByteArray());
  }

  private static void json(Map<String, byte[]> files, String path, String text) {
    files.put("assets/minecraft/" + path + ".json", text.getBytes(StandardCharsets.UTF_8));
  }

  /// One box of a model, textured on every face.
  private static String element(String from, String to) {
    var faces = new ArrayList<String>();
    for (var side : List.of("down", "up", "north", "south", "west", "east"))
      faces.add("\"" + side + "\":{\"texture\":\"#all\"}");
    return "{\"from\":[%s],\"to\":[%s],\"faces\":{%s}}"
        .formatted(from, to, String.join(",", faces));
  }

  private static void model(
      Map<String, byte[]> files, String name, String texture, String from, String to) {
    json(
        files,
        "models/block/" + name,
        "{\"textures\":{\"all\":\"minecraft:block/%s\"},\"elements\":[%s]}"
            .formatted(texture, element(from, to)));
  }

  private static void cube(Map<String, byte[]> files, String name) {
    model(files, name, name, "0,0,0", "16,16,16");
    json(
        files,
        "blockstates/" + name,
        "{\"variants\":{\"\":{\"model\":\"minecraft:block/%s\"}}}".formatted(name));
  }

  private static void wall(Map<String, byte[]> files, String name, String texture) {
    model(files, name + "_post", texture, "4,0,4", "12,16,12");
    model(files, name + "_side", texture, "5,0,0", "11,14,8");
    model(files, name + "_side_tall", texture, "5,0,0", "11,16,8");
    var parts = new ArrayList<String>();
    parts.add(
        "{\"when\":{\"up\":\"true\"},\"apply\":{\"model\":\"minecraft:block/%s_post\"}}"
            .formatted(name));
    var sides = List.of("north", "east", "south", "west");
    for (int i = 0; i < sides.size(); i++)
      for (var height : List.of("low", "tall"))
        parts.add(
            "{\"when\":{\"%s\":\"%s\"},\"apply\":{\"model\":\"minecraft:block/%s_side%s\",\"y\":%d}}"
                .formatted(
                    sides.get(i), height, name, height.equals("low") ? "" : "_tall", 90 * i));
    json(files, "blockstates/" + name, "{\"multipart\":[%s]}".formatted(String.join(",", parts)));
  }
}
