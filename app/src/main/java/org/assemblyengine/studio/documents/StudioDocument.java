package org.assemblyengine.studio.documents;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.assemblyengine.studio.artifacts.ReceiptInspection;
import org.assemblyengine.studio.artifacts.SiteWriteLock;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.contracts.DesignFiles;
import org.assemblyengine.studio.contracts.DurableFiles;
import org.assemblyengine.studio.contracts.LibraryStore;
import org.assemblyengine.studio.contracts.NewerWorld;
import org.assemblyengine.studio.contracts.SitePath;
import org.jspecify.annotations.Nullable;

/// A local document buffer and the disk version its next save expects. The owner must serialize
/// access and perform file operations away from the UI thread.
public final class StudioDocument {
  /// The inspected scope and the site's current document inventory. Resolve each read against the
  /// site's path policy, including when a document is reloaded after opening.
  public interface WorldSite {
    Path root();

    Optional<WorldInspection.World> world();

    Path initialFile();

    List<Path> documentFiles();

    Path resolve(Path relative);
  }

  public enum SaveResult {
    SAVED,
    CONFLICT
  }

  /// The disk version that prevented a save. An overwrite decision applies to this version of this
  /// document, including when the file was absent.
  public static final class SaveConflict {
    private final StudioDocument owner;
    private final DiskVersion disk;

    private SaveConflict(StudioDocument owner, DiskVersion disk) {
      this.owner = owner;
      this.disk = disk;
    }

    public boolean belongsTo(StudioDocument document) {
      return owner == document;
    }

    /// Compare and reload may only use a staged read of the bytes that blocked this save.
    public boolean matches(ReloadSnapshot snapshot) {
      return owner == snapshot.owner && disk.equals(snapshot.version);
    }
  }

  private record DiskVersion(@Nullable String sha256) {
    private static final DiskVersion MISSING = new DiskVersion(null);

    private static DiskVersion ofBytes(byte[] bytes) {
      return ofDigest(newDigest().digest(bytes));
    }

    private static DiskVersion ofDigest(byte[] digest) {
      return new DiskVersion(HexFormat.of().formatHex(digest));
    }
  }

  public enum ReloadResult {
    RELOADED,
    DIRTY
  }

  /// A site boundary rejected a file. Its explanation is safe to show beside the action.
  public static final class SiteFileFailure extends IOException {
    private SiteFileFailure(String message) {
      super(message);
    }
  }

  private final Path path;
  private final @Nullable Path siteRoot;
  private final @Nullable Path requestedPath;
  private final @Nullable WorldSite world;
  private DiskVersion diskBaseline;
  private String savedText;
  private String text;

  public static final class ReloadSnapshot {
    private final StudioDocument owner;
    private final DiskVersion version;
    private final String text;

    private ReloadSnapshot(StudioDocument owner, byte[] bytes, String text) {
      this.owner = owner;
      this.version = DiskVersion.ofBytes(bytes);
      this.text = text;
    }

    /// The text the file held when it was read.
    public String text() {
      return text;
    }
  }

  /// Captures the serialized document state before a staged external rewrite.
  public static final class AdoptionBaseline {
    private final StudioDocument owner;
    private final DiskVersion diskBaseline;
    private final String savedText;
    private final String text;

    private AdoptionBaseline(StudioDocument owner) {
      this.owner = owner;
      diskBaseline = owner.diskBaseline;
      savedText = owner.savedText;
      text = owner.text;
    }
  }

  private StudioDocument(
      Path path, @Nullable Path siteRoot, @Nullable Path requestedPath, byte[] bytes, String text) {
    this(path, siteRoot, requestedPath, bytes, text, null);
  }

  private StudioDocument(
      Path path,
      @Nullable Path siteRoot,
      @Nullable Path requestedPath,
      byte[] bytes,
      String text,
      @Nullable WorldSite world) {
    this.path = path;
    this.world = world;
    this.siteRoot = siteRoot;
    this.requestedPath = requestedPath;
    this.diskBaseline = DiskVersion.ofBytes(bytes);
    this.savedText = text;
    this.text = text;
  }

  public static StudioDocument open(Path path) throws IOException {
    Path absolute = path.toAbsolutePath().normalize();
    byte[] bytes;
    try {
      bytes = Files.readAllBytes(absolute);
    } catch (NoSuchFileException missing) {
      throw missingFile(missing);
    }
    return new StudioDocument(absolute, null, null, bytes, decode(bytes));
  }

  /// Opens a site document and retains its canonical boundary for later operations.
  public static StudioDocument openInSite(Path root, Path relative) throws IOException {
    if (relative.isAbsolute()) throw new SiteFileFailure("Choose a file inside this site.");
    Path canonicalRoot = root.toRealPath();
    NewerWorld.requireOlderForm(canonicalRoot);
    Path requested = canonicalRoot.resolve(relative).normalize();
    if (!requested.startsWith(canonicalRoot))
      throw new SiteFileFailure("This file is outside the site.");
    Path canonical;
    try {
      canonical = requested.toRealPath();
    } catch (NoSuchFileException missing) {
      throw missingFile(missing);
    }
    if (!canonical.startsWith(canonicalRoot))
      throw new SiteFileFailure("This file points outside the site.");
    byte[] bytes;
    try {
      bytes = Files.readAllBytes(canonical);
    } catch (NoSuchFileException missing) {
      throw missingFile(missing);
    }
    return new StudioDocument(canonical, canonicalRoot, requested, bytes, decode(bytes));
  }

  /// Keep the inspected scope with the document so a later reload or save cannot fall back to
  /// legacy paths. The world's document walk excludes generated records and private stores.
  public static StudioDocument openWorld(WorldSite site, Path relative) throws IOException {
    if (site.world().isEmpty()) throw new SiteFileFailure("Open an inspected world first.");
    if (relative.isAbsolute() || !relative.normalize().equals(relative))
      throw new SiteFileFailure("Choose a file inside this world.");
    var bytes = readWorld(site, relative);
    var target = site.root().resolve(relative);
    return new StudioDocument(target, site.root(), target, bytes, decode(bytes), site);
  }

  private static byte[] readWorld(WorldSite site, Path relative) throws IOException {
    checkWorldPath(site, relative);
    var observation = SitePath.observe(site.root(), relative);
    if (observation == null) throw new NoSuchFileException(relative.toString());
    var bytes = observation.readBytes(Integer.MAX_VALUE - 1L);
    checkWorldPath(site, relative);
    return bytes;
  }

  static void checkWorldPath(WorldSite site, Path relative) throws IOException {
    if (relative.startsWith(Path.of(".ae-world", "libraries"))
        && relative.toString().endsWith(".aekit")
        && LibraryStore.libraryOf(site.root(), site.root().resolve(relative)) != null) {
      site.world().orElseThrow().checkCurrent();
      var file = SitePath.observe(site.root(), relative);
      if (file == null || !file.attributes().isRegularFile())
        throw new NoSuchFileException(relative.toString());
      var path = site.root().resolve(relative);
      SitePath.requireSingleLink(path, path);
      return;
    }
    try {
      site.resolve(relative);
    } catch (UncheckedIOException e) {
      throw e.getCause();
    }
  }

  /// Opens the exact file observed by a saved site edit, without resolving a design alias.
  public static StudioDocument openGuarded(
      Path root, Path relative, SitePath.Observation observation) throws IOException {
    var bytes = observation.readBytes(Integer.MAX_VALUE - 1L);
    var target = root.resolve(relative);
    return new StudioDocument(target, root, target, bytes, decode(bytes));
  }

  private static IOException missingFile(NoSuchFileException cause) {
    return new IOException(
        "The file no longer exists. Restore it or refresh the site files, then try again.", cause);
  }

  private void checkSitePath() throws IOException {
    if (siteRoot == null) return;
    if (world != null) {
      checkWorldPath(world, siteRoot.relativize(path));
      return;
    }
    if (!siteRoot.toRealPath().equals(siteRoot))
      throw new SiteFileFailure("The site folder moved.");
    // A document that has a site was opened by the path a person asked for.
    var requested = Objects.requireNonNull(requestedPath);
    Path current;
    try {
      current = requested.toRealPath();
    } catch (NoSuchFileException missing) {
      // A file inside a site has a folder above it.
      current =
          Objects.requireNonNull(requested.getParent())
              .toRealPath()
              .resolve(requested.getFileName());
    }
    var folder = Objects.requireNonNull(path.getParent());
    if (!current.startsWith(siteRoot)
        || !current.equals(path)
        || !folder.toRealPath().equals(folder)) {
      throw movedFile();
    }
  }

  private static String decode(byte[] bytes) throws IOException {
    try {
      return StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString();
    } catch (CharacterCodingException error) {
      throw new IOException("The file is not valid UTF-8. Use valid UTF-8 and try again.", error);
    }
  }

  public Path path() {
    return path;
  }

  public String text() {
    return text;
  }

  public void setText(String text) {
    this.text = Objects.requireNonNull(text);
  }

  /// Why this file takes no edits, or null when it can be saved.
  public @Nullable String readOnlyReason() {
    if (siteRoot == null) return null;
    var locked = LibraryStore.readOnlyReason(siteRoot, path);
    if (locked != null || world == null) return locked;
    var relative = world.root().relativize(path);
    var data = Path.of(world.world().orElseThrow().assembly().name(), "data");
    if (relative.startsWith(data) && relative.toString().endsWith(".aekit")) return null;
    return world.documentFiles().contains(relative)
        ? null
        : "Only the world headers and design files can be edited here.";
  }

  public boolean dirty() {
    return diskBaseline.equals(DiskVersion.MISSING) || !text.equals(savedText);
  }

  /// Checks the current bytes immediately before replacing the file, including external deletion.
  public SaveResult save() throws IOException {
    return trySave().isEmpty() ? SaveResult.SAVED : SaveResult.CONFLICT;
  }

  /// Returns the disk version if it prevented the save, or empty if the file was saved.
  public Optional<SaveConflict> trySave() throws IOException {
    return replace(diskBaseline);
  }

  /// Replaces the disk version approved in the conflict prompt. Returns a new conflict if the disk
  /// version has changed again, or empty if the file was saved.
  public Optional<SaveConflict> tryOverwrite(SaveConflict approved) throws IOException {
    if (!approved.belongsTo(this))
      throw new IllegalArgumentException("Conflict belongs to another document");
    return replace(approved.disk);
  }

  /// [#trySave] for a kit file, whose folder can be gone as well, as after a checkout of a branch
  /// without it. The file is then gone: the save conflicts, and overwriting makes the folder again.
  public Optional<SaveConflict> trySaveRemakingFolder() throws IOException {
    return replaceRemakingFolder(diskBaseline);
  }

  /// [#tryOverwrite] that makes the file's folder again if it is gone.
  public Optional<SaveConflict> tryOverwriteRemakingFolder(SaveConflict approved)
      throws IOException {
    if (!approved.belongsTo(this))
      throw new IllegalArgumentException("Conflict belongs to another document");
    return replaceRemakingFolder(approved.disk);
  }

  private Optional<SaveConflict> replaceRemakingFolder(DiskVersion expected) throws IOException {
    if (world != null) return replace(expected);
    requireOlderForm();
    if (siteRoot != null
        && readOnlyReason() == null
        && Files.notExists(path.getParent(), LinkOption.NOFOLLOW_LINKS)) {
      walkToFolder(false);
      if (!expected.equals(DiskVersion.MISSING))
        return Optional.of(new SaveConflict(this, DiskVersion.MISSING));
      walkToFolder(true);
    }
    return replace(expected);
  }

  /// Walks from the site to the file's folder one name at a time and follows no link, so that no
  /// folder is ever made through one.
  ///
  /// @param make whether to make what is missing, or only to refuse what is in the way
  private void walkToFolder(boolean make) throws IOException {
    var root = Objects.requireNonNull(siteRoot);
    if (!root.toRealPath().equals(root)) throw new SiteFileFailure("The site folder moved.");
    var relative = root.relativize(path);
    SitePath.requireWritable(root, relative);
    var folder = root;
    // The caller found the file's folder gone. Were that the site itself, the check above threw.
    for (var name : Objects.requireNonNull(relative.getParent())) {
      folder = folder.resolve(name);
      if (Files.notExists(folder, LinkOption.NOFOLLOW_LINKS)) {
        if (!make) return;
        Files.createDirectory(folder);
      } else if (!Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS)) {
        throw movedFile();
      }
    }
  }

  private SiteFileFailure movedFile() {
    return new SiteFileFailure(
        Objects.requireNonNull(requestedPath).getFileName()
            + " now points to a different file. Restore the original file location.");
  }

  /// Asked before anything else at a write, so that a converted world is never answered with a
  /// conflict or a moved folder, both of which offer a way to write.
  private void requireOlderForm() throws NewerWorld.Refused {
    if (siteRoot != null) NewerWorld.requireOlderForm(siteRoot);
  }

  private Optional<SaveConflict> replace(DiskVersion expected) throws IOException {
    if (world != null) {
      var lock = new SiteWriteLock(world.root(), world.world().orElseThrow().format());
      return lock.restoring(() -> replaceChecked(expected));
    }
    requireOlderForm();
    return replaceChecked(expected);
  }

  private Optional<SaveConflict> replaceChecked(DiskVersion expected) throws IOException {
    checkSitePath();
    // Refused here, at the write, so that no route to a save reaches the library store.
    var locked = readOnlyReason();
    if (locked != null) throw new SiteFileFailure(locked);
    if (world != null) checkHeader(world);
    byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
    Path temporary = DesignFiles.temporaryBeside(path, ".studio-");
    try {
      Files.write(temporary, bytes);
      DesignFiles.keepMode(temporary, path);
      DurableFiles.force(temporary);
      checkSitePath();
      // Prepare the replacement first so slow writes do not widen the conflict-check window.
      // The final comparison and atomic move are separate filesystem operations.
      var current = readDiskVersion();
      if (!current.equals(expected)) return Optional.of(new SaveConflict(this, current));
      DurableFiles.replace(temporary, path);
    } finally {
      Files.deleteIfExists(temporary);
    }
    diskBaseline = DiskVersion.ofBytes(bytes);
    savedText = text;
    return Optional.empty();
  }

  /// The world lock is held here for both saves and approved overwrites. Only the exact header
  /// paths have these rules. An ordinary design can use the same block names.
  void checkHeader(WorldSite site) throws IOException {
    var scope = site.world().orElseThrow();
    var relative = site.root().relativize(path);
    if (relative.equals(site.initialFile())) {
      DesignText.checkWorldHeader(text, scope.format().world());
      return;
    }
    var name = scope.assembly().name();
    if (!relative.equals(Path.of(name, "assembly.ae"))) return;
    var dimension = DesignText.assemblyDimension(text, name);
    var current = DesignText.assemblyDimension(decode(readWorld(site, relative)), name);
    if (dimension.equals(current)) return;
    var history = ReceiptInspection.discover(scope.format());
    if (history.status() != ReceiptInspection.DiscoveryStatus.ABSENT
            && (history.status() != ReceiptInspection.DiscoveryStatus.AVAILABLE
                || !history.receiptIds().isEmpty())
        || !Files.notExists(
            site.root().resolve(".ae-world/history/legacy"), LinkOption.NOFOLLOW_LINKS))
      throw new SiteFileFailure(
          "Changing the dimension of a world with history requires a migration.");
  }

  private DiskVersion readDiskVersion() throws IOException {
    try {
      if (siteRoot != null) return readSiteDiskVersion();
      try (var input = Files.newInputStream(path)) {
        return readVersion(input);
      }
    } catch (NoSuchFileException missing) {
      if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) return DiskVersion.MISSING;
      throw missing;
    }
  }

  private DiskVersion readSiteDiskVersion() throws IOException {
    var root = Objects.requireNonNull(siteRoot);
    var relative = root.relativize(path);
    var current = SitePath.observe(root, relative);
    if (current == null) {
      // An unobservable path (such as a reserved name with the wrong case) is not proof of absence.
      if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) return DiskVersion.MISSING;
      throw new SiteFileFailure("Cannot safely access " + relative + ". Refresh the site files.");
    }
    if (!current.attributes().isRegularFile())
      throw new SiteFileFailure(
          relative + " is no longer a regular file. Restore the design file.");
    return current.read(StudioDocument::readVersion);
  }

  private static DiskVersion readVersion(InputStream input) throws IOException {
    // Stream the hash because an external edit can be larger than the document buffer.
    var digest = newDigest();
    new DigestInputStream(input, digest).transferTo(OutputStream.nullOutputStream());
    return DiskVersion.ofDigest(digest.digest());
  }

  private static MessageDigest newDigest() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException error) {
      throw new IllegalStateException("SHA-256 is unavailable", error);
    }
  }

  public ReloadResult reload() throws IOException {
    if (dirty()) {
      return ReloadResult.DIRTY;
    }
    discardAndReload();
    return ReloadResult.RELOADED;
  }

  /// Keeps the buffer if reading or decoding the replacement fails.
  public void discardAndReload() throws IOException {
    publishReload(readReload());
  }

  /// Reads a replacement without changing the buffer or its conflict baseline.
  public ReloadSnapshot readReload() throws IOException {
    if (world != null) {
      var bytes = readWorld(world, world.root().relativize(path));
      return new ReloadSnapshot(this, bytes, decode(bytes));
    }
    checkSitePath();
    byte[] bytes = Files.readAllBytes(path);
    return new ReloadSnapshot(this, bytes, decode(bytes));
  }

  /// The exact UTF-8 text the completed edit wrote, independent of any later disk observation.
  public ReloadSnapshot writtenSnapshot(String written) {
    return new ReloadSnapshot(this, written.getBytes(StandardCharsets.UTF_8), written);
  }

  /// Captures state while this document's serial owner is idle.
  public AdoptionBaseline adoptionBaseline() {
    return new AdoptionBaseline(this);
  }

  /// Adopts a staged read only if this document is still clean and unchanged. The owner must
  /// separately check tab identity, buffer and content generation before calling.
  public boolean adoptReload(AdoptionBaseline expected, ReloadSnapshot snapshot) {
    if (expected.owner != this || snapshot.owner != this)
      throw new IllegalArgumentException("Snapshot belongs to another document");
    if (dirty()
        || !expected.text.equals(expected.savedText)
        || !text.equals(expected.text)
        || !diskBaseline.equals(expected.diskBaseline)) return false;
    publishReload(snapshot);
    return true;
  }

  /// Whether the staged read matches the disk version the next save expects. Call it where this
  /// document's owner serializes access.
  public boolean holds(ReloadSnapshot disk) {
    if (disk.owner != this)
      throw new IllegalArgumentException("Snapshot belongs to another document");
    return diskBaseline.equals(disk.version);
  }

  /// Publishes a replacement only after the owner has checked its UI state.
  public void publishReload(ReloadSnapshot snapshot) {
    if (snapshot.owner != this)
      throw new IllegalArgumentException("Reload belongs to another document");
    diskBaseline = snapshot.version;
    savedText = snapshot.text;
    text = snapshot.text;
  }

  /// Publishes a completed deletion. Even an exact copy of the old saved text is now a new disk
  /// version. Keep both texts for history and expect absence when saving.
  public void publishDeletion() {
    diskBaseline = DiskVersion.MISSING;
  }

  /// Puts back the text and disk expectation captured before a reload. Undo must restore what
  /// saving checks, including confirmed absence.
  public void restore(AdoptionBaseline state) {
    if (state.owner != this)
      throw new IllegalArgumentException("State belongs to another document");
    diskBaseline = state.diskBaseline;
    savedText = state.savedText;
    text = state.text;
  }
}
