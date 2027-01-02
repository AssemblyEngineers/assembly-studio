package org.assemblyengine.studio.contracts;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import org.jspecify.annotations.Nullable;

/// Keeps legacy readers and writers out of world layouts. Only the Engine inspection can authorize
/// opening a world, including one selected through its assembly folder.
public final class NewerWorld {
  public static final String TITLE = "This world needs a newer Studio";
  private static final String OPEN =
      "It was made with a newer version of Assembly. Update Studio to open it.";
  public static final String TEXT = OPEN + " Your files are unchanged.";

  /// The title and the text as one message, for a place with room for only one.
  public static final String SENTENCE = TITLE + ". " + TEXT;

  /// What a failure that may have changed files adds to its own message. It makes no claim about
  /// them.
  public static final String ADVICE = TITLE + ". " + OPEN;

  private NewerWorld() {}

  /// The command directory for `ae world inspect --json`, or empty for a legacy site or an
  /// unrelated folder. Keep the original selection for checking the response. A marker alone can
  /// require inspection even when a header is missing, but never identifies a valid world.
  public static Optional<Path> inspectionRoot(Path selected) {
    Path folder = selected.toAbsolutePath().normalize();
    if (worldStoreOrConversion(folder)) return Optional.of(folder);
    if (!WorldFiles.notExists(folder.resolve(SiteFile.NAME), LinkOption.NOFOLLOW_LINKS))
      return Optional.empty();
    Path parent = folder.getParent();
    boolean assembly = header(folder.resolve("assembly.ae"));
    boolean world = header(folder.resolve("world.ae"));
    // Inside an assembly, world.ae can be an ordinary design. Its parent still owns the store.
    if ((assembly || !world) && parent != null && rootCandidate(parent)) return Optional.of(parent);
    return assembly || world ? Optional.of(folder) : Optional.empty();
  }

  private static boolean rootCandidate(Path folder) {
    return worldStoreOrConversion(folder)
        || WorldFiles.notExists(folder.resolve(SiteFile.NAME), LinkOption.NOFOLLOW_LINKS)
            && header(folder.resolve("world.ae"));
  }

  private static boolean worldStoreOrConversion(Path folder) {
    if (folder.getFileName() == null) return false;
    try {
      checkConversion(folder);
    } catch (IOException interrupted) {
      return true;
    }
    return !WorldFiles.notExists(folder.resolve(".ae-world"), LinkOption.NOFOLLOW_LINKS);
  }

  /// Staging and cleanup can outlast the marker. Refuse even an unreadable operation path.
  public static void checkConversion(Path root) throws IOException {
    Path name = root.getFileName();
    if (name == null) throw new IOException("A world must have a named root");
    String sibling = "." + name + ".ae-conversion";
    for (Path path :
        List.of(
            root.resolve(".ae-conversion"),
            root.resolveSibling(sibling),
            root.resolveSibling(sibling + ".complete"))) {
      if (!WorldFiles.notExists(path, LinkOption.NOFOLLOW_LINKS))
        throw new IOException("World conversion or undo may be in progress: " + path);
    }
  }

  private static boolean header(Path path) {
    return !WorldFiles.notExists(path, LinkOption.NOFOLLOW_LINKS)
        && !WorldFiles.isDirectory(path, LinkOption.NOFOLLOW_LINKS);
  }

  /// Legacy callers must refuse even a supported world. Their paths are relative to a site.
  public static boolean at(Path folder) {
    return inspectionRoot(folder).isPresent();
  }

  /// [#at] for a file that no site is known for. The nearest `site.ae` above it ends the search:
  /// the file belongs to that site, and an `assembly.ae` below it is one of the site's designs.
  /// Studio's own folder belongs to no site.
  public static boolean holds(Path file) {
    var absolute = file.toAbsolutePath();
    var own = Path.of(System.getProperty("user.home"), ".config", "assembly-studio");
    if (absolute.startsWith(own)) return false;
    var found = false;
    for (var folder = absolute.getParent(); folder != null; folder = folder.getParent()) {
      // A site can explain a design filename, but cannot clear a nested store or conversion.
      if (worldStoreOrConversion(folder)) return true;
      if (WorldFiles.exists(folder.resolve(SiteFile.NAME), LinkOption.NOFOLLOW_LINKS)) return false;
      found = found || header(folder.resolve("world.ae")) || header(folder.resolve("assembly.ae"));
    }
    return found;
  }

  /// Call this at the moment of a write, not once when the site opens: another program can convert
  /// the folder while its window is open. The check and the write that follows are not atomic.
  public static void requireOlderForm(Path root) throws Refused {
    if (at(root)) throw new Refused();
  }

  /// [#requireOlderForm] for a file that no site is known for.
  public static void requireOlderFormAbove(Path file) throws Refused {
    if (holds(file)) throw new Refused();
  }

  /// Whether this refusal is `failure`, or any part of what led to it.
  public static boolean stopped(@Nullable Throwable failure) {
    if (failure == null) return false;
    if (failure instanceof Refused || stopped(failure.getCause())) return true;
    for (var other : failure.getSuppressed()) if (stopped(other)) return true;
    return false;
  }

  /// What to say about a failed action.
  ///
  /// @param again whether trying again can help
  public record Words(String headline, @Nullable String reason, boolean again) {
    /// The headline and the reason as one message.
    public String line() {
      if (reason == null) return headline;
      return TITLE.equals(headline) ? SENTENCE : headline + " " + reason;
    }
  }

  private static final Words WHOLE = new Words(TITLE, TEXT, false);

  /// The words for a message that is already written. [#SENTENCE] alone is the refusal; a message
  /// that ends with [#ADVICE] reports more than that, and keeps its own text.
  public static Words words(String headline, @Nullable String reason) {
    if (TITLE.equals(headline) || SENTENCE.equals(headline) || SENTENCE.equals(reason))
      return WHOLE;
    var advised = headline.endsWith(ADVICE) || reason != null && reason.endsWith(ADVICE);
    return new Words(headline, reason, !advised);
  }

  /// The words for `failure`, which the caller would report as `headline` and `reason`. Only a
  /// refusal that is the whole failure replaces them and says that the files are unchanged. One
  /// inside another failure may have met a world that Studio had already written to.
  public static Words words(Throwable failure, String headline, @Nullable String reason) {
    var bare = failure;
    while ((bare instanceof CompletionException
            || bare instanceof ExecutionException
            || bare instanceof UncheckedIOException)
        && bare.getCause() != null) bare = bare.getCause();
    return bare instanceof Refused ? WHOLE : afterWrite(failure, headline, reason);
  }

  /// [#words] for an action that had already written when `failure` stopped it.
  public static Words afterWrite(Throwable failure, String headline, @Nullable String reason) {
    if (!stopped(failure)) return words(headline, reason);
    return new Words(headline, reason == null ? ADVICE : reason + " " + ADVICE, false);
  }

  /// A write or an opening that the newer form refuses.
  public static final class Refused extends IOException {
    private static final long serialVersionUID = 1;

    public Refused() {
      super(SENTENCE);
    }

    /// What a stack trace prints. It shows this refusal inside other failures too, some of which
    /// changed files first, so it makes no claim about them.
    @Override
    public String getLocalizedMessage() {
      return ADVICE;
    }
  }
}
