package org.assemblyengine.studio.workspace.dock;

import static java.util.Objects.requireNonNull;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import org.assemblyengine.studio.lifecycle.SaveQueue;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.jspecify.annotations.Nullable;

/// Where one site's saved pane layout lives.
///
/// The file sits in Studio's own configuration folder, never in the site, so saving a layout
/// changes nothing a site owns. The name carries a short hash of the site's path, so two sites with
/// the same folder name keep separate layouts.
///
/// @param file the layout file, or null when this window has no configuration folder to keep one in
public record LayoutStore(@Nullable Path file) {
  private static final int MAX_LAYOUT_BYTES = 1024 * 1024;
  private static final SaveQueue WRITES = new SaveQueue("studio-layout-save-");

  /// Retains privately owned bytes from a fresh host snapshot or disk read.
  public static final class Layout {
    private final byte[] xml;

    public Layout(byte[] xml) {
      this.xml = xml;
    }

    public InputStream input() {
      return new ByteArrayInputStream(xml);
    }
  }

  /// A store that cannot keep a layout, for a window opened without preferences.
  public static final LayoutStore NONE = new LayoutStore(null);

  /// In v6, task panes share the left slot and Run and Findings share the drawer. Studio leaves the
  /// v5 file intact because its pane positions belong to the old layout. Only the drawer height and
  /// left width carry over through [#readSizes()].
  public static final String GENERATION = "v6";

  private static final String PREVIOUS_GENERATION = "v5";

  /// The store for a site, under the folder that holds the preferences file.
  public static LayoutStore forSite(
      @Nullable StudioPreferences preferences, SiteScope scope, String siteName) {
    if (preferences == null) return NONE;
    var directory = scope.windowSettings(preferences.directory().resolve("layouts"));
    return new LayoutStore(
        directory.resolve(GENERATION).resolve(stem(scope.root(), siteName) + ".xml"));
  }

  public static LayoutStore forSite(
      @Nullable StudioPreferences preferences, Path siteRoot, String siteName) {
    return forSite(preferences, SiteScope.legacy(siteRoot.toAbsolutePath().normalize()), siteName);
  }

  /// The file name, without its extension, that Studio's per-site files use: the site's name and a
  /// short hash of its path. Every per-site store names its file this way, so a site's state has
  /// the same name in each folder.
  public static String stem(Path siteRoot, String siteName) {
    var key = siteRoot.toAbsolutePath().normalize().toString();
    var name =
        siteName.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-|-$", "");
    return name + "-" + hash(key);
  }

  private static String hash(String text) {
    try {
      var digest =
          MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(digest, 0, 4);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is part of every Java runtime", e);
    }
  }

  /// Layout generations do not change the per-site key shared with asset archive choices.
  public static boolean currentGeneration(@Nullable Path file) {
    return file != null && file.getParent() != null && file.getParent().endsWith(GENERATION);
  }

  /// Whether a layout has been saved.
  public boolean exists() throws IOException {
    if (!currentGeneration(file)) return false;
    var file = kept();
    awaitWrite(file);
    return Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS);
  }

  public Layout read() throws IOException {
    if (!currentGeneration(file))
      throw new IOException(
          "This saved layout belongs to an older workspace layout. Save a new layout first.");
    if (!exists()) throw new IOException("No layout is saved for this site. Save one first.");
    byte[] xml;
    try (var input = Files.newInputStream(kept(), LinkOption.NOFOLLOW_LINKS)) {
      xml = input.readNBytes(MAX_LAYOUT_BYTES + 1);
    }
    if (xml.length > MAX_LAYOUT_BYTES) throw new IOException("The saved layout is too large.");
    // ModernDocking's parser configures live pane properties, and must run on EDT. Validate the
    // bounded in-memory input first so that parser cannot read external entities or local files.
    var layout = new Layout(xml);
    validate(layout);
    return layout;
  }

  private static void validate(Layout layout) throws IOException {
    var factory = XMLInputFactory.newFactory();
    factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
    factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
    try {
      var reader = factory.createXMLStreamReader(layout.input());
      try {
        int depth = 0;
        while (reader.hasNext()) {
          switch (reader.next()) {
            case XMLStreamConstants.DTD -> throw new XMLStreamException("No layout DTD allowed");
            case XMLStreamConstants.START_ELEMENT -> {
              if (++depth > 64 || depth == 1 && !reader.getLocalName().equals("app-layout"))
                throw new XMLStreamException("Invalid layout structure");
            }
            case XMLStreamConstants.END_ELEMENT -> depth--;
            default -> {}
          }
        }
      } finally {
        reader.close();
      }
    } catch (XMLStreamException failure) {
      throw new IOException(
          "The saved layout could not be read. Save a new layout first.", failure);
    }
  }

  /// The layout file, for what runs only once the store is known to have one.
  private Path kept() {
    return requireNonNull(file, "This store keeps no layout");
  }

  private Path sizesFile() {
    var file = kept();
    return file.resolveSibling(file.getFileName() + ".sizes");
  }

  public PaneLayout.Sizes readSizes() throws IOException {
    var remembered = readRememberedSizes();
    return remembered == null ? PaneLayout.Sizes.defaults() : remembered;
  }

  /// A missing sizes file leaves the host free to fit its first window.
  public PaneLayout.@Nullable Sizes readRememberedSizes() throws IOException {
    if (file == null) return null;
    awaitWrite(sizesFile());
    return rememberedSizes();
  }

  private PaneLayout.@Nullable Sizes rememberedSizes() throws IOException {
    var current = readSizes(sizesFile());
    if (current != null) return current;
    var previous = previousSizesFile();
    var earlier = previous == null ? null : readSizes(previous);
    if (earlier == null) return null;
    // The editor's share was of a pair that had the Inspector beside it, so the fresh fit decides
    // it again; the right width named the old Inspector column and is not a pin's.
    var defaults = PaneLayout.Sizes.defaults();
    return new PaneLayout.Sizes(earlier.left(), defaults.right(), Double.NaN, earlier.bottom());
  }

  /// Each value is checked on its own, so one bad number does not cost the others.
  private static PaneLayout.@Nullable Sizes readSizes(Path path) throws IOException {
    try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
      var words = new String(input.readNBytes(129), StandardCharsets.UTF_8).strip().split(" ");
      if (words.length != 4) return null;
      var defaults = PaneLayout.Sizes.defaults();
      int left = width(words[0], defaults.left());
      int right = width(words[1], defaults.right());
      double editor = share(words[2], defaults.editor());
      double bottom = share(words[3], defaults.bottom());
      return new PaneLayout.Sizes(left, right, editor, bottom);
    } catch (java.nio.file.NoSuchFileException ignored) {
      return null;
    }
  }

  private static int width(String word, int fallback) {
    try {
      int value = Integer.parseInt(word);
      return value > 0 && value <= 10000 ? value : fallback;
    } catch (NumberFormatException bad) {
      return fallback;
    }
  }

  private static double share(String word, double fallback) {
    try {
      double value = Double.parseDouble(word);
      return value > 0 && value < 1 ? value : fallback;
    } catch (NumberFormatException bad) {
      return fallback;
    }
  }

  private @Nullable Path previousSizesFile() {
    var file = kept();
    var folder = file.getParent();
    if (folder == null || folder.getParent() == null) return null;
    return folder.resolveSibling(PREVIOUS_GENERATION).resolve(file.getFileName() + ".sizes");
  }

  private Path pinFile() {
    var file = kept();
    return file.resolveSibling(file.getFileName() + ".pin");
  }

  /// The builder's choice about the Inspector on the right: true to pin it, false for an explicit
  /// unpin, null when they have made none and the window width decides.
  public @Nullable Boolean readInspectorPin() throws IOException {
    if (file == null) return null;
    awaitWrite(pinFile());
    try (var input = Files.newInputStream(pinFile(), LinkOption.NOFOLLOW_LINKS)) {
      return switch (new String(input.readNBytes(16), StandardCharsets.UTF_8).strip()) {
        case "pinned" -> true;
        case "unpinned" -> false;
        default -> null;
      };
    } catch (java.nio.file.NoSuchFileException ignored) {
      return null;
    }
  }

  public CompletableFuture<Void> saveInspectorPin(boolean pinned) {
    if (file == null) return CompletableFuture.completedFuture(null);
    return write(pinFile(), (pinned ? "pinned" : "unpinned").getBytes(StandardCharsets.UTF_8));
  }

  public CompletableFuture<Void> saveSizes(PaneLayout.Sizes sizes) {
    if (file == null) return CompletableFuture.completedFuture(null);
    return write(sizesFile(), encode(sizes));
  }

  /// Saves the sizes named in `chosen` and keeps the file's others, for a window that closed before
  /// it had read them.
  CompletableFuture<Void> saveChosenSizes(PaneLayout.Sizes sizes, Set<PaneLayout.Size> chosen) {
    if (file == null) return CompletableFuture.completedFuture(null);
    return WRITES.enqueue(
        sizesFile(),
        () -> {
          // Read in the write's own turn, behind every save accepted before it.
          var remembered = rememberedSizes();
          replace(sizesFile(), encode(remembered == null ? sizes : remembered.with(chosen, sizes)));
        });
  }

  private static byte[] encode(PaneLayout.Sizes sizes) {
    String text = sizes.left() + " " + sizes.right() + " " + sizes.editor() + " " + sizes.bottom();
    return text.getBytes(StandardCharsets.UTF_8);
  }

  public CompletableFuture<Void> save(Layout layout) {
    return write(kept(), layout.xml);
  }

  private static CompletableFuture<Void> write(Path file, byte[] bytes) {
    return WRITES.enqueue(file, () -> replace(file, bytes));
  }

  private static void replace(Path file, byte[] bytes) throws IOException {
    Files.createDirectories(file.getParent());
    Path temporary = Files.createTempFile(file.getParent(), "layout-", ".tmp");
    try {
      Files.write(temporary, bytes);
      Files.move(
          temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    } finally {
      Files.deleteIfExists(temporary);
    }
  }

  private static void awaitWrite(Path file) throws IOException {
    try {
      WRITES.forFile(file).get();
    } catch (InterruptedException cancelled) {
      Thread.currentThread().interrupt();
      throw new InterruptedIOException("Reading the saved layout was cancelled.");
    } catch (ExecutionException failure) {
      throw new IOException("Could not wait for the saved layout.", failure);
    }
  }

  /// Completes after all earlier accepted layout writes.
  public static CompletableFuture<Void> flushWrites() {
    return WRITES.flush();
  }
}
