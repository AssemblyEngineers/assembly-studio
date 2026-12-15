package org.assemblyengine.studio.workspace;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.Objects;
import java.util.function.Supplier;
import java.util.zip.ZipFile;
import org.assemblyengine.studio.cli.RenderGeneration;

/// Checks an archive against the consumer's inputs. Only a selection usable by the preview can
/// become a site preference.
final class ArchiveSelection {
  enum Surface {
    PREVIEW,
    RENDER
  }

  enum Eligibility {
    SHARED,
    RENDER_ONLY,
    REFUSED
  }

  /// Each check creates a new instance. The scene uses its identity to rebuild the atlas even when
  /// a replacement archive has the same path.
  record Checked(Path path, String game, Stamp stamp) {
    boolean stillAvailable() {
      try {
        return stamp.equals(Stamp.read(path))
            && Objects.equals(game, GameAssets.archiveGame(path).orElse(null));
      } catch (IOException | SecurityException changed) {
        return false;
      }
    }
  }

  record Decision(Eligibility eligibility, Checked archive, String message) {
    static Decision refuse(String message) {
      return new Decision(Eligibility.REFUSED, null, message);
    }

    static Decision shared(Checked archive) {
      return new Decision(Eligibility.SHARED, archive, null);
    }

    static Decision renderOnly(Checked archive, String message) {
      return new Decision(Eligibility.RENDER_ONLY, archive, message);
    }
  }

  record BlockListGame(String version, boolean changed) {}

  private record Stamp(Object key, long size, FileTime modified) {
    static Stamp read(Path path) throws IOException {
      var attributes = Files.readAttributes(path, BasicFileAttributes.class);
      if (!attributes.isRegularFile()) throw new IOException("Archive is not a regular file.");
      return new Stamp(attributes.fileKey(), attributes.size(), attributes.lastModifiedTime());
    }
  }

  static boolean usableRenderPath(Path path) {
    try {
      RenderGeneration.validateArchivePath(path.toString());
      return true;
    } catch (IllegalArgumentException invalid) {
      return false;
    }
  }

  static Decision inspect(
      Path path, Surface surface, String planGame, Supplier<BlockListGame> blockList) {
    var file = inspectFile(path, surface);
    if (file.eligibility() == Eligibility.REFUSED) return file;
    var mismatch = planGameProblem(file.archive(), planGame);
    if (mismatch != null) return Decision.refuse(mismatch);
    if (file.eligibility() == Eligibility.RENDER_ONLY || blockList == null) return file;
    return compatible(file.archive(), planGame, blockList.get());
  }

  private static Decision inspectFile(Path path, Surface surface) {
    try {
      boolean previewable = Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS);
      if (!previewable && surface == Surface.PREVIEW)
        return Decision.refuse("The 3D view needs a regular asset archive.");
      var stamp = Stamp.read(path);
      try (var zip = new ZipFile(path.toFile())) {
        var archive = new Checked(path, GameAssets.archiveGame(zip).orElse(null), stamp);
        if (!stamp.equals(Stamp.read(path)))
          return Decision.refuse("The asset archive changed. Choose it again.");
        // AE accepts an empty ZIP or a link to a ZIP. The atlas needs a nonempty, regular file.
        return previewable && zip.size() > 0
            ? Decision.shared(archive)
            : Decision.renderOnly(archive, "The 3D view needs a regular, nonempty archive.");
      }
    } catch (IOException | RuntimeException unreadable) {
      return Decision.refuse("Studio could not read this file as an asset archive.");
    }
  }

  static String planGameProblem(Checked archive, String planGame) {
    if (archive == null
        || archive.game() == null
        || planGame == null
        || planGame.equals(archive.game())) return null;
    return "This archive is for game version "
        + archive.game()
        + ". The saved plan uses "
        + planGame
        + ".";
  }

  private static Decision compatible(Checked archive, String planGame, BlockListGame list) {
    if (list.changed()) return Decision.refuse("The block list changed. Choose the archive again.");
    var previewGame = list.version();
    if (previewGame == null)
      return Decision.renderOnly(
          archive, "The 3D view needs a readable block list to use this archive.");
    if (archive.game() == null)
      return Decision.renderOnly(
          archive, "Studio could not read the game version from this archive.");
    if (previewGame.equals(archive.game())) return Decision.shared(archive);
    if (planGame != null && planGame.equals(archive.game()))
      return Decision.renderOnly(archive, "The 3D view uses game version " + previewGame + ".");
    return Decision.refuse(
        "This archive is for game version "
            + archive.game()
            + ". Choose one for "
            + previewGame
            + ".");
  }

  private ArchiveSelection() {}
}
