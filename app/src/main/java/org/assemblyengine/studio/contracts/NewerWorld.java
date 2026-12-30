package org.assemblyengine.studio.contracts;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.jspecify.annotations.Nullable;

/// The one place that decides whether a folder holds a world in the form a newer version of
/// Assembly writes, and what Studio says about it. Studio reads nothing from such a folder and
/// writes nothing into it.
public final class NewerWorld {
  public static final String TITLE = "This world needs a newer Studio";
  public static final String TEXT =
      "It was made with a newer version of Assembly. Update Studio to open it."
          + " Your files are unchanged.";

  /// The title and the text as one message, for a place with room for only one.
  public static final String SENTENCE = TITLE + ". " + TEXT;

  private NewerWorld() {}

  /// A folder with `site.ae` is a site in today's form, whatever else it holds.
  public static boolean at(Path folder) {
    return Files.notExists(folder.resolve("site.ae"))
        && (Files.isRegularFile(folder.resolve("world.ae"))
            || Files.isRegularFile(folder.resolve("assembly.ae")));
  }

  /// [#at] for a folder above `file`, for a file that no site is known for.
  public static boolean holds(Path file) {
    for (var folder = file.toAbsolutePath().getParent();
        folder != null;
        folder = folder.getParent()) if (at(folder)) return true;
    return false;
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

  /// Whether `shown`, a failure's text such as a stack trace, holds this refusal.
  public static boolean saidIn(@Nullable String shown) {
    return shown != null && shown.contains(SENTENCE);
  }

  /// A write or an opening that the newer form refuses.
  public static final class Refused extends IOException {
    private static final long serialVersionUID = 1;

    public Refused() {
      super(SENTENCE);
    }
  }
}
