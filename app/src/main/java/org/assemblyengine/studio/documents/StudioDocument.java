package org.assemblyengine.studio.documents;

import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.Objects;
import org.assemblyengine.studio.contracts.DesignFiles;
import org.assemblyengine.studio.contracts.SitePath;

/// A local document buffer and the disk version from which it was loaded or saved. The owner must
/// serialize access and perform file operations away from the UI thread.
public final class StudioDocument {
  public enum SaveResult {
    SAVED,
    CONFLICT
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
  private final Path siteRoot;
  private final Path requestedPath;
  private byte[] baseline;
  private String savedText;
  private String text;

  public static final class ReloadSnapshot {
    private final StudioDocument owner;
    private final byte[] bytes;
    private final String text;

    private ReloadSnapshot(StudioDocument owner, byte[] bytes, String text) {
      this.owner = owner;
      this.bytes = bytes;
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
    private final byte[] baseline;
    private final String savedText;
    private final String text;

    private AdoptionBaseline(StudioDocument owner) {
      this.owner = owner;
      baseline = owner.baseline.clone();
      savedText = owner.savedText;
      text = owner.text;
    }
  }

  private StudioDocument(
      Path path, Path siteRoot, Path requestedPath, byte[] baseline, String text) {
    this.path = path;
    this.siteRoot = siteRoot;
    this.requestedPath = requestedPath;
    this.baseline = baseline;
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
    if (!siteRoot.toRealPath().equals(siteRoot))
      throw new SiteFileFailure("The site folder moved.");
    Path current;
    try {
      current = requestedPath.toRealPath();
    } catch (NoSuchFileException missing) {
      current = requestedPath.getParent().toRealPath().resolve(requestedPath.getFileName());
    }
    if (!current.startsWith(siteRoot)
        || !current.equals(path)
        || !path.getParent().toRealPath().equals(path.getParent())) {
      throw new SiteFileFailure(
          requestedPath.getFileName()
              + " now points to a different file. Restore the original file location.");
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

  public boolean dirty() {
    return !text.equals(savedText);
  }

  /// Checks the current bytes immediately before replacing the file, including external deletion.
  public SaveResult save() throws IOException {
    return replace(baseline);
  }

  /// Replaces an externally changed or deleted file after an explicit user decision.
  public void overwrite() throws IOException {
    replace(null);
  }

  private SaveResult replace(byte[] expectedBytes) throws IOException {
    checkSitePath();
    byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
    Path temporary = DesignFiles.temporaryBeside(path, ".studio-");
    try {
      Files.write(temporary, bytes);
      DesignFiles.keepMode(temporary, path);
      checkSitePath();
      // Prepare the replacement first so slow writes do not widen the conflict-check window.
      // The final read and move are separate filesystem operations, not a compare-and-swap.
      if (expectedBytes != null) {
        try {
          if (siteRoot == null) {
            if (!Arrays.equals(expectedBytes, Files.readAllBytes(path))) return SaveResult.CONFLICT;
          } else {
            var current = SitePath.observe(siteRoot, siteRoot.relativize(path));
            if (current == null) return SaveResult.CONFLICT;
            // Only a regular file with other bytes is a conflict. A folder, or anything else that
            // is not a file now, cannot be saved over at all.
            if (!current.attributes().isRegularFile())
              throw new SiteFileFailure(
                  siteRoot.relativize(path)
                      + " is no longer a regular file. Restore the design file.");
            if (current.attributes().size() != expectedBytes.length
                || !Arrays.equals(expectedBytes, current.readBytes(expectedBytes.length)))
              return SaveResult.CONFLICT;
          }
        } catch (NoSuchFileException missing) {
          return SaveResult.CONFLICT;
        }
      }
      Files.move(
          temporary, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    } finally {
      Files.deleteIfExists(temporary);
    }
    baseline = bytes;
    savedText = text;
    return SaveResult.SAVED;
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
    if (!expected.text.equals(expected.savedText)
        || !text.equals(expected.text)
        || !savedText.equals(expected.savedText)
        || !Arrays.equals(baseline, expected.baseline)) return false;
    publishReload(snapshot);
    return true;
  }

  /// Whether `disk` holds the bytes this document was loaded from or last saved, so nothing has
  /// changed the file since. Call it where this document's owner serializes access.
  public boolean holds(ReloadSnapshot disk) {
    if (disk.owner != this)
      throw new IllegalArgumentException("Snapshot belongs to another document");
    return Arrays.equals(baseline, disk.bytes);
  }

  /// Publishes a replacement only after the owner has checked its UI state.
  public void publishReload(ReloadSnapshot snapshot) {
    if (snapshot.owner != this)
      throw new IllegalArgumentException("Reload belongs to another document");
    baseline = snapshot.bytes;
    savedText = snapshot.text;
    text = snapshot.text;
  }

  /// Puts back a state captured before a reload, so undoing the reload returns to the version the
  /// builder had and to the disk version it was loaded from, which saving still checks.
  public void restore(AdoptionBaseline state) {
    if (state.owner != this)
      throw new IllegalArgumentException("State belongs to another document");
    baseline = state.baseline.clone();
    savedText = state.savedText;
    text = state.text;
  }
}
