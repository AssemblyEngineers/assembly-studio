package org.assemblyengine.studio.workspace.command;

import java.nio.file.Path;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.workspace.site.SiteMemory;
import org.jspecify.annotations.Nullable;

/// "Use this server" for one open site: the servers file and server its command forms start with.
///
/// A servers file in the site's folder is never remembered. The Servers window refuses such a file
/// when it loads one, and this is where the choice is used, so it is refused here as well: a
/// servers file holds keys and a site folder is shared. That check reads the disk, so it is made
/// off the event thread, and the answer comes after it. Nothing is said to have been chosen before
/// then, and of two choices made close together only the later is taken, however their checks
/// happen to end.
public final class SiteServerChoice {
  /// What became of a choice.
  public enum Outcome {
    /// The site's command forms start with the server from now on.
    USED,
    /// The file is in the site's folder, and the site's server is as it was.
    IN_SITE,
    /// Studio keeps nothing for this site, so there is nowhere to remember a server.
    NOT_KEPT,
    /// Where the file is could not be checked, so it was not taken, and the site's server is as it
    /// was.
    NOT_CHECKED,
    /// A later choice was made before this one was checked. That one has the say, and its own
    /// answer.
    REPLACED
  }

  private final @Nullable SiteMemory memory;
  private final Path site;
  private final Executor diskReads;
  private final Executor eventThread;
  private final java.util.function.BiPredicate<Path, Path> inSite;

  /// @param memory what Studio keeps for the site, or null when it keeps nothing
  /// @param diskReads runs the check of where the file is, which must not be the event thread
  /// @param eventThread runs what follows the check, on the thread the choices are made on
  public SiteServerChoice(
      @Nullable SiteMemory memory, Path site, Executor diskReads, Executor eventThread) {
    this(memory, site, diskReads, eventThread, ServerFileLocation::inSite);
  }

  /// @param inSite whether a file is in a site's folder, given the site and then the file, which a
  ///   test replaces with one that fails
  SiteServerChoice(
      @Nullable SiteMemory memory,
      Path site,
      Executor diskReads,
      Executor eventThread,
      java.util.function.BiPredicate<Path, Path> inSite) {
    this.memory = memory;
    this.site = site;
    this.diskReads = diskReads;
    this.eventThread = eventThread;
    this.inSite = inSite;
  }

  /// Chooses a server for the site. Call on the event thread.
  ///
  /// @param answer told what became of the choice, on the event thread, once it is known
  public void use(Path file, String name, SiteState.ServerFacts facts, Consumer<Outcome> answer) {
    if (memory == null) {
      answer.accept(Outcome.NOT_KEPT);
      return;
    }
    var selection = memory.beginServerUpdate();
    diskReads.execute(() -> {
      // The check runs where nobody sees it fail. Left to end its thread, the caller would
      // wait for an answer for good, saying it is checking. A file that was not checked is
      // not taken, since it may be in the site.
      Boolean checked;
      try {
        checked = inSite.test(site, file);
      } catch (RuntimeException | Error failure) {
        checked = null;
      }
      var within = checked;
      eventThread.execute(() -> {
        if (!selection.current()) {
          answer.accept(Outcome.REPLACED);
        } else if (within == null) {
          answer.accept(Outcome.NOT_CHECKED);
        } else if (within) {
          answer.accept(Outcome.IN_SITE);
        } else {
          selection.remember(file, name, facts);
          answer.accept(Outcome.USED);
        }
      });
    });
  }
}
