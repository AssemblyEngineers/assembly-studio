package org.assemblyengine.studio.demo;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.contracts.NewerWorld;
import org.assemblyengine.studio.documents.StudioDocument.WorldSite;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.EngineTimer;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.jspecify.annotations.Nullable;

/// A site as the demo shows it.
///
/// The site's files are read from disk under `demo/sites/<site>/`. Everything the engine would
/// report about them comes from recorded replies: the language server's under `demo/lsp/<site>/`
/// (see [DemoLanguageServer]) and `ae check` event streams under `demo/commands/<site>/`.
/// Connecting the real engine replaces those recordings and leaves the files as they are.
public final class DemoSite implements WorldSite {
  /// A compiled plan of the site, from its manifest.
  ///
  /// @param id the plan's full id
  /// @param elements how many elements the plan lowers
  /// @param blocking whether the plan has an error finding, which stops it from being applied
  public record Plan(String id, int elements, boolean blocking) {
    private static final int SHORT_ID_LENGTH = 10;

    /// The id cut to the length the interface shows.
    public String shortId() {
      return id.substring(0, SHORT_ID_LENGTH);
    }
  }

  /// One scan, numbered when it started. A design-only scan has no text file listing.
  public record Listing(long started, List<Path> files, Optional<List<Path>> textFiles) {
    public Listing {
      files = List.copyOf(files);
      textFiles = textFiles.map(List::copyOf);
    }

    public Listing(long started, List<Path> files) {
      this(started, files, Optional.empty());
    }

    /// No scan at all, such as one that could not read the site. It never replaces a listing.
    public static Listing none() {
      return new Listing(0, List.of());
    }
  }

  /// `site.ae` first, then the rest by path.
  private static final Comparator<Path> DESIGN_ORDER =
      Comparator.comparing((Path file) -> !file.toString().equals("site.ae"))
          .thenComparing(Path::toString);

  private final Path root;
  private final LanguageServer lsp;
  private final @Nullable RecordedSite recording;
  private final @Nullable WorldDocuments world;
  private final AtomicLong scans = new AtomicLong();
  // The number of the published listing; the files found when the site opened count as 0.
  private long published;
  private long publishedText;
  private List<Path> textFiles = List.of();
  private volatile Inventory inventory;

  private record Inventory(List<Path> designs, List<Path> documents, List<Path> editorFiles) {}

  DemoSite(Path root, LanguageServer lsp, boolean demo, List<Path> files) {
    this(root, lsp, demo ? RecordedSite.diagnostic(root) : null, new Listing(0, files));
  }

  private DemoSite(
      Path root, LanguageServer lsp, @Nullable RecordedSite recording, Listing listing) {
    this(root, lsp, recording, null, listing);
  }

  private DemoSite(
      Path root,
      LanguageServer lsp,
      @Nullable RecordedSite recording,
      @Nullable WorldDocuments world,
      Listing listing) {
    this.root = root;
    this.lsp = lsp;
    this.recording = recording;
    this.world = world;
    textFiles = listing.textFiles().orElseGet(List::of);
    inventory = inventory(listing.files(), textFiles);
  }

  /// Opens the site in the given directory, which must be `<demo>/sites/<site>`.
  ///
  /// The recordings are found by that layout, as siblings of `sites` named for the site.
  public static DemoSite open(Path siteDir) {
    var root = siteDir.toAbsolutePath().normalize();
    return new DemoSite(
        root, recordedLanguage(root), RecordedSite.diagnostic(root), scan(root, 0, true));
  }

  /// Opens a recorded sample from its own replay, with its design file as the first editor tab.
  public static DemoSite openSample(Path siteDir, Path design) throws IOException {
    var root = siteDir.toAbsolutePath().normalize();
    var listing = scan(root, 0, true);
    if (!listing.files().contains(design))
      throw new IOException("Missing example design " + design);
    var language = recordedLanguage(root);
    var recording = RecordedSite.sample(root, design, language);
    return new DemoSite(root, language, recording, listing);
  }

  private static DemoLanguageServer recordedLanguage(Path root) {
    var demo = demoDir(root);
    if (demo == null)
      throw new IllegalArgumentException(
          "Choose a site folder under the recorded demo’s sites folder.");
    return new DemoLanguageServer(demo.resolve("lsp").resolve(root.getFileName()));
  }

  /// Opens a local site without consulting demo recordings.
  public static DemoSite openLocal(Path siteDir) {
    return openLocal(siteDir, org.assemblyengine.studio.lsp.EngineTimer::wallClock);
  }

  /// As above, with the timers its engines keep their deadlines on.
  public static DemoSite openLocal(
      Path siteDir, java.util.function.Supplier<org.assemblyengine.studio.lsp.EngineTimer> timers) {
    try {
      var root = siteDir.toRealPath();
      if (!Files.isDirectory(root)) {
        throw new IOException("Choose a site directory: " + siteDir);
      }
      NewerWorld.requireOlderForm(root);
      var siteFile = root.resolve("site.ae");
      if (!Files.isRegularFile(siteFile)
          || !Files.isReadable(siteFile)
          || !siteFile.toRealPath().startsWith(root)) {
        throw new IOException("The site directory must contain a readable site.ae file: " + root);
      }
      return new DemoSite(root, new LanguageServerSession(timers), null, scan(root, 0, true));
    } catch (IOException e) {
      throw new UncheckedIOException("Cannot open site " + siteDir + ": " + e.getMessage(), e);
    }
  }

  /// Opens the inspected scope offline. A language session must still inspect again on launch.
  public static DemoSite openWorld(WorldInspection.World inspected) {
    return openWorld(inspected, EngineTimer::wallClock);
  }

  public static DemoSite openWorld(WorldInspection.World inspected, Supplier<EngineTimer> timers) {
    var documents = new WorldDocuments(inspected);
    var listing = documents.scan(0, true);
    return new DemoSite(
        inspected.format().root(), new LanguageServerSession(timers), null, documents, listing);
  }

  /// The inspection that opened this window, independent of the language session's connection.
  @Override
  public Optional<WorldInspection.World> world() {
    return Optional.ofNullable(world).map(WorldDocuments::inspection);
  }

  public boolean isDemo() {
    return recording != null;
  }

  /// The recorded presentation, when this site operates offline against saved replies.
  public Optional<RecordedSite> recording() {
    return Optional.ofNullable(recording);
  }

  public DemoLanguageServer demoLsp() {
    if (!isDemo()) {
      throw new IllegalStateException("This site has no demo language server");
    }
    return (DemoLanguageServer) lsp;
  }

  /// The language server that answers for this site.
  public LanguageServer lsp() {
    return lsp;
  }

  /// The site's directory, absolute and normalized.
  @Override
  public Path root() {
    return root;
  }

  /// The inspected world name, or the directory name for a legacy site.
  public String name() {
    return world == null ? root.getFileName().toString() : world.inspection().format().world();
  }

  /// Root-relative designs, with `site.ae` first for a legacy site. A world's designs belong to its
  /// assembly and exclude both headers.
  ///
  /// A path that starts with a dot, such as anything under `.ae` where the engine keeps plans, is
  /// not a design file and is left out.
  public List<Path> designFiles() {
    return inventory.designs();
  }

  /// Language documents in opening order, including the headers.
  @Override
  public List<Path> documentFiles() {
    return inventory.documents();
  }

  @Override
  public Path initialFile() {
    return world == null ? Path.of("site.ae") : WorldDocuments.WORLD_HEADER;
  }

  /// The paths that can be opened in the editor, including ordinary UTF-8 text files.
  public List<Path> editorFiles() {
    return inventory.editorFiles();
  }

  private Inventory inventory(List<Path> designs, List<Path> text) {
    var documents =
        world == null
            ? designs
            : Stream.concat(world.headers().stream(), designs.stream()).toList();
    return new Inventory(
        designs, documents, Stream.concat(documents.stream(), text.stream()).toList());
  }

  /// Discovers design files and other text files together. Call from a background worker.
  public Listing discoverEditorFiles() {
    long started = scans.incrementAndGet();
    return world == null ? scan(root, started, true) : world.scan(started, true);
  }

  /// Scans without changing the published snapshot. Call from a background worker.
  public Listing discoverDesignFiles() {
    long started = scans.incrementAndGet();
    return world == null ? scan(root, started, false) : world.scan(started, false);
  }

  /// A legacy scan can supply its own reader. An inspected world always uses its scoped walk.
  public Listing discoverDesignFiles(Supplier<List<Path>> scan) {
    if (world != null) return discoverDesignFiles();
    long started = scans.incrementAndGet();
    try {
      NewerWorld.requireOlderForm(root);
      var listing = new Listing(started, scan.get());
      NewerWorld.requireOlderForm(root);
      return listing;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /// Publishes a completed listing unless a scan that started later is already published, so a slow
  /// scan never brings back a file that a newer scan found deleted, nor drops one it found.
  public synchronized void publishDesignFiles(Listing listing) {
    if (listing.started() <= published && listing.started() <= publishedText) return;
    if (world != null) world.checkListing(listing);
    var designs = inventory.designs();
    if (listing.started() > published) {
      published = listing.started();
      designs = listing.files();
    }
    if (listing.started() > publishedText && listing.textFiles().isPresent()) {
      publishedText = listing.started();
      textFiles = listing.textFiles().orElseThrow();
    }
    inventory = inventory(designs, textFiles);
  }

  /// A listing published after this point can supersede a read still waiting for delivery.
  public synchronized long beforeDocumentRead() {
    return published;
  }

  public boolean isWorldDesign(Path file) {
    return world != null && world.isDesign(file);
  }

  /// A newer listing that omitted the design may have observed its removal or rename.
  public synchronized boolean needsFreshRead(Path file, long beforeRead) {
    return published > beforeRead && isWorldDesign(file) && !inventory.designs().contains(file);
  }

  /// A successful scoped read can reach a new design before the watcher publishes its listing.
  /// Include it before the editor decides whether to serve it and allow edits.
  public synchronized boolean includeOpenedDesign(Path file) {
    if (!isWorldDesign(file) || inventory.designs().contains(file)) return false;
    addDesignFile(file);
    return true;
  }

  /// Lists a design file Studio has just created, without waiting for a scan of the folder.
  ///
  /// A scan that started before the file existed is then never published, so it cannot take the
  /// file out of the listing again.
  ///
  /// @param file the path relative to the site root
  public synchronized void addDesignFile(Path file) {
    if (world != null) world.checkDesign(file);
    published = scans.incrementAndGet();
    if (inventory.designs().contains(file)) return;
    var designs = new ArrayList<>(inventory.designs());
    designs.add(file);
    designs.sort(world == null ? DESIGN_ORDER : WorldDocuments.ORDER);
    inventory = inventory(List.copyOf(designs), textFiles);
  }

  public static List<Path> scanFiles(WorldInspection.World world) {
    return new WorldDocuments(world).scan(0, false).files();
  }

  public static List<Path> scanFiles(Path root) {
    return scan(root, 0, false).files();
  }

  private static Listing scan(Path root, long started, boolean includeText) {
    var files = new ArrayList<Path>();
    var text = new ArrayList<Path>();
    try {
      checkScanInterrupted();
      NewerWorld.requireOlderForm(root);
      Files.walkFileTree(
          root,
          new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs)
                throws IOException {
              checkScanInterrupted();
              var relative = root.relativize(dir);
              // A dot folder belongs to a tool, such as an agent's `.claude`, and holds nothing
              // the builder edits here, as `.ae` holds nothing for a design file.
              if (!dir.equals(root)
                  && (managed(relative) || dir.getFileName().toString().startsWith("."))) {
                return FileVisitResult.SKIP_SUBTREE;
              }
              return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs)
                throws IOException {
              checkScanInterrupted();
              if (!attrs.isRegularFile() && !Files.isRegularFile(file))
                return FileVisitResult.CONTINUE;
              var relative = root.relativize(file);
              if (managed(relative)) return FileVisitResult.CONTINUE;
              if (isDesignFilePath(relative)) {
                if (designPath(root, file)) files.add(relative);
              } else if (includeText && !engineRecords(relative) && textFile(root, file)) {
                text.add(relative);
              }
              return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException failure)
                throws IOException {
              if (failure != null) throw failure;
              checkScanInterrupted();
              return FileVisitResult.CONTINUE;
            }
          });
      checkScanInterrupted();
      NewerWorld.requireOlderForm(root);
      files.sort(DESIGN_ORDER);
      text.sort(Comparator.comparing(Path::toString));
      return new Listing(started, files, includeText ? Optional.of(text) : Optional.empty());
    } catch (IOException e) {
      throw new UncheckedIOException("Cannot list site files in " + root, e);
    }
  }

  /// Whether a relative path can name a design file, before checking its type or target.
  public static boolean isDesignFilePath(Path file) {
    if (!file.toString().endsWith(".ae")) return false;
    for (var part : file) if (part.toString().startsWith(".")) return false;
    return !file.getName(0).toString().equalsIgnoreCase("data");
  }

  private static boolean managed(Path relative) {
    for (var part : relative) {
      if (part.toString().equalsIgnoreCase(".ae") || part.toString().equalsIgnoreCase(".git"))
        return true;
    }
    return false;
  }

  /// Whether a path is under `receipts` or `index` at the root, the engine's receipts and the
  /// ownership index an Apply or Roll back writes. Their records are left out of the site's files,
  /// so the tree shows these folders only when a design file is in them. A design file there is
  /// listed and opened like any other, since nothing stops the engine reading it.
  private static boolean engineRecords(Path relative) {
    var top = relative.getName(0).toString();
    return relative.getNameCount() > 1
        && (top.equalsIgnoreCase("receipts") || top.equalsIgnoreCase("index"));
  }

  private static final int TEXT_SAMPLE_BYTES = 4096;

  static boolean textFile(Path root, Path candidate) {
    try {
      var realRoot = root.toRealPath();
      var target = candidate.toRealPath();
      if (!target.startsWith(realRoot) || managed(realRoot.relativize(target))) return false;
      try (var in = Files.newInputStream(target)) {
        var sample = in.readNBytes(TEXT_SAMPLE_BYTES);
        var chars = CharBuffer.allocate(sample.length);
        // Ignore a UTF-8 character split at the sample boundary. Opening decodes the whole file.
        if (StandardCharsets.UTF_8
            .newDecoder()
            .decode(ByteBuffer.wrap(sample), chars, sample.length < TEXT_SAMPLE_BYTES)
            .isError()) return false;
        chars.flip();
        while (chars.hasRemaining()) {
          char ch = chars.get();
          if (Character.isISOControl(ch) && ch != '\n' && ch != '\r' && ch != '\t' && ch != '\f')
            return false;
        }
        return true;
      }
    } catch (IOException unreadable) {
      return false;
    }
  }

  private static boolean designPath(Path root, Path file) throws IOException {
    var realRoot = root.toRealPath();
    var target = file.toRealPath();
    return target.startsWith(realRoot)
        && !realRoot.relativize(target).getName(0).toString().equalsIgnoreCase("data");
  }

  static void checkScanInterrupted() throws InterruptedIOException {
    if (Thread.currentThread().isInterrupted()) {
      throw new InterruptedIOException("Site file scan was interrupted");
    }
  }

  /// Resolves an existing path. Only legacy sites may follow symbolic links.
  @Override
  public Path resolve(Path file) {
    try {
      if (world != null) return world.resolve(file);
      if (file.isAbsolute() || !root.resolve(file).normalize().startsWith(root)) {
        throw new IOException("Path is outside the site: " + file);
      }
      var resolved = root.resolve(file).toRealPath();
      if (!resolved.startsWith(root.toRealPath())) {
        throw new IOException("Path is outside the site: " + file);
      }
      return resolved;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /// Reads a document's text from disk.
  ///
  /// @param file the path relative to the site root, as [#editorFiles] returns it
  /// @throws UncheckedIOException if the file cannot be read
  public String read(Path file) {
    try {
      if (world != null) return world.read(file);
      return Files.readString(resolve(file));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /// The demo plans under `.ae/plans` in directory name order, or none for a local site.
  public List<Plan> plans() {
    if (!isDemo()) {
      return List.of();
    }
    var dir = root.resolve(".ae/plans");
    if (!Files.isDirectory(dir)) {
      return List.of();
    }

    var plans = new ArrayList<Plan>();
    try (Stream<Path> planDirs = Files.list(dir)) {
      for (var planDir : planDirs.sorted().toList()) {
        var manifest =
            Json.object(Objects.requireNonNull(Json.read(planDir.resolve("manifest.json"))));
        plans.add(
            new Plan(
                (String) Objects.requireNonNull(manifest.get("plan_id")),
                Json.array(Objects.requireNonNull(manifest.get("elements"))).size(),
                (Boolean) Objects.requireNonNull(manifest.get("blocking"))));
      }
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    return plans;
  }

  /// The recorded `ae check` of a receipt, if the demo has one.
  ///
  /// @param receipt a receipt id as [#receipts] returns it
  public Optional<CheckRun> check(String receipt) {
    if (!isDemo()) {
      return Optional.empty();
    }
    var stream =
        Objects.requireNonNull(demoDir(root))
            .resolve("commands")
            .resolve(root.getFileName())
            .resolve("check-" + receipt + ".jsonl");
    return CheckRun.read(stream);
  }

  /// The recorded event lines of a command, as the engine printed them, if the demo has them.
  ///
  /// @param command the name of the recording under `demo/commands/<site>/`, such as
  ///   `fetch-snapshot`
  public Optional<List<String>> recordedEvents(String command) {
    if (!isDemo()) {
      return Optional.empty();
    }
    var recording =
        Objects.requireNonNull(demoDir(root))
            .resolve("commands")
            .resolve(root.getFileName())
            .resolve(command + ".jsonl");
    if (!Files.isRegularFile(recording)) {
      return Optional.empty();
    }
    try {
      return Optional.of(Files.readAllLines(recording));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /// The ids of the site's receipts with the highest id first, so the latest receipt leads, or none
  /// when it has applied nothing.
  public List<String> receipts() {
    if (!isDemo()) {
      return List.of();
    }
    var dir = root.resolve("receipts");
    if (!Files.isDirectory(dir)) {
      return List.of();
    }

    try (Stream<Path> receiptDirs = Files.list(dir)) {
      return receiptDirs
          .map(receiptDir -> receiptDir.getFileName().toString())
          .sorted(Comparator.reverseOrder())
          .toList();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /// The demo directory that holds `sites/` and the recordings, given a site's root.
  private static @Nullable Path demoDir(Path siteRoot) {
    var parent = siteRoot.getParent();
    return parent == null ? null : parent.getParent();
  }
}
