package org.assemblyengine.studio.proposal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.CopyOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.studio.artifacts.SiteWriteLock;
import org.assemblyengine.studio.checkpoint.LeftAlone;
import org.assemblyengine.studio.contracts.DurableFiles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Random but repeatable histories of agent turns over a few kits, with links and folders put where
/// kits were, checked against a plain record of what each kit held when its checkpoint was taken.
///
/// The rule checked throughout: what a checkpoint held is on disk, in a review that is still open,
/// or in a saved copy, until the builder gives it up by keeping changes or closing a held review.
class KitHistoryTest {
  private static final long SEED = 272;
  private static final int HISTORIES = 16;
  private static final int STEPS = 24;
  private static final List<String> KITS =
      List.of("data/kits/a.aekit", "data/kits/b.aekit", "data/k2/c.aekit");

  /// Forcing each file to disk would take most of the run and changes nothing checked here.
  private static final DurableFiles.Steps UNFORCED =
      new DurableFiles.Steps() {
        @Override
        public void forceFile(Path file) {}

        @Override
        public void move(Path temporary, Path target, CopyOption... options) throws IOException {
          Files.move(temporary, target, options);
        }

        @Override
        public void forceFolder(Path folder) {}
      };

  @TempDir Path temp;

  @Test
  void whatACheckpointHeldIsNotLost() throws Exception {
    var seen = new TreeMap<String, Integer>();
    ScopedValue.where(DurableFiles.STEPS, UNFORCED)
        .call(() -> {
          for (int i = 0; i < HISTORIES; i++) new History(SEED + i, seen).run();
          return null;
        });
    // The histories are only worth their time while they reach the cases they are here for.
    for (var expected :
        List.of(
            "older format",
            "undone",
            "review held open",
            "folder cleared and restored",
            "file undo",
            "acceptance undone",
            "stopped and finished",
            "kept again",
            "held review stayed open"))
      assertTrue(seen.getOrDefault(expected, 0) > 0, expected + " not reached: " + seen);
  }

  private interface Restore {
    void run(Proposal proposal) throws IOException;
  }

  private final class History {
    private final Random random;
    private final Map<String, Integer> seen;
    private final List<String> log = new ArrayList<>();
    private final Path site;
    private final Path cache;
    private Proposal proposal;

    /// The plain record: each kit the open review's checkpoint held, by path, with its text.
    private final Map<String, String> held = new LinkedHashMap<>();

    private int written;

    History(long seed, Map<String, Integer> seen) throws IOException {
      random = new Random(seed);
      this.seen = seen;
      var root = Files.createDirectories(temp.resolve("h" + seed));
      site = Files.createDirectories(root.resolve("site")).toRealPath();
      cache = root.resolve("cache");
      log.add("seed " + seed);
      Files.writeString(site.resolve("notes.txt"), "where the links lead\n");
      Files.createDirectories(site.resolve("elsewhere"));
      design();
      for (var kit : KITS) write(kit);
      proposal = Proposal.open(cache, site);
    }

    void run() throws IOException {
      try {
        for (int step = 0; step < STEPS; step++) {
          for (int n = random.nextInt(3); n > 0; n--) disturb();
          if (!proposal.isOpen()) start();
          else decide();
          if (random.nextInt(4) == 0) reopen();
          check();
        }
      } catch (IOException | RuntimeException failed) {
        throw new AssertionError(failed + "\n" + String.join("\n", log), failed);
      }
    }

    private void start() throws IOException {
      var now = kitsOnDisk();
      var checkpoint = proposal.startAgentTurn(Optional.empty());
      held.clear();
      held.putAll(now);
      log.add("start " + held.keySet());
      if (random.nextInt(3) == 0) {
        asOlderFormat(checkpoint.directory().resolve("manifest.json"));
        count("older format");
        reopen();
      }
      for (int n = 1 + random.nextInt(3); n > 0; n--) disturb();
    }

    private void decide() throws IOException {
      int choice = random.nextInt(10);
      if (choice < 4) undo();
      else if (choice < 6) undoFiles();
      else if (choice < 9) keep();
      else disturb();
    }

    private void undo() throws IOException {
      var confirmed = proposal.pendingReject();
      log.add("undo " + confirmed.plan());
      var clearing =
          confirmed.plan().written().stream()
              .anyMatch(path -> Files.isDirectory(site.resolve(path), LinkOption.NOFOLLOW_LINKS));
      if (random.nextInt(3) > 0) proposal.reject(confirmed);
      else {
        var plan = confirmed.plan();
        stopping(
            plan.written().size() + plan.deleted().size(),
            stopping -> stopping.reject(stopping.pendingReject()));
      }
      if (clearing) count("folder cleared and restored");
      afterUndo();
    }

    private void undoFiles() throws IOException {
      var shown = shown();
      var pending =
          shown.files().stream()
              .filter(file -> !proposal.decidedFiles().containsKey(file.path()))
              .toList();
      if (pending.isEmpty()) return;
      log.add("undo files " + pending.stream().map(Review.FileDiff::path).toList());
      proposal.undoReviewedFiles(shown, pending, true);
      count("file undo");
      afterUndo();
    }

    /// Runs `restore` and stops it after its change number `last`, as a crash after the last one
    /// does, then opens the store again, which has to finish it.
    private void stopping(int last, Restore restore) throws IOException {
      try {
        restore.run(Proposal.open(cache, site, new Crashing(last)));
      } catch (Crashing.Crash stopped) {
        log.add("stopped");
        count("stopped and finished");
      }
      proposal = Proposal.open(cache, site);
      check(proposal.interruptedRestore().isEmpty(), "the stopped restore was not finished");
    }

    /// The comparison as Studio shows it, after it has dropped the decisions it overtook.
    private Review shown() throws IOException {
      var compared = proposal.compare(Optional.empty(), "");
      proposal.applyInvalidations(compared.invalidations());
      return compared.review();
    }

    private void afterUndo() throws IOException {
      var unrestored =
          proposal.isOpen()
              ? proposal.unrestored().stream().map(LeftAlone::path).toList()
              : List.<String>of();
      for (var kit : held.entrySet()) {
        if (kit.getValue().equals(kitsOnDisk().get(kit.getKey()))) continue;
        check(
            unrestored.contains(kit.getKey()),
            kit.getKey() + " is neither back nor keeping the review open");
      }
      if (proposal.isOpen()) count("review held open");
      else {
        count("undone");
        held.clear();
      }
    }

    private void keep() throws IOException {
      var before = contents();
      var accepted = proposal.acceptForHistory(shown(), Optional.empty());
      log.add("keep " + accepted.files().changes());
      check(before.equals(contents()), "keeping changed a file");
      // Keeping is the builder's word that what is on disk is what they want.
      var givenUp = new LinkedHashMap<>(held);
      held.clear();
      if (random.nextBoolean()) return;
      var live = contents();
      if (random.nextInt(3) > 0) proposal.replayAcceptance(accepted, false);
      else
        stopping(
            accepted.files().changes().size(),
            stopping -> stopping.replayAcceptance(stopping.keepAcceptedProposal(), false));
      log.add("undo the keep");
      count("acceptance undone");
      var after = contents();
      after.addAll(stored(accepted.files().after().directory()));
      check(after.containsAll(live), "undoing the keep lost a file");
      for (var kit : givenUp.entrySet()) {
        var path = kit.getKey();
        if (accepted.files().before().contains(path) && !obstructed(path))
          check(kit.getValue().equals(kitsOnDisk().get(path)), path + " did not come back");
      }
      if (random.nextBoolean()) keepAgain();
      else closeTheHeldReview(accepted);
    }

    private void keepAgain() throws IOException {
      try {
        proposal.accept(Optional.empty());
        log.add("keep again");
        count("kept again");
      } catch (IOException refused) {
        // The one refusal these histories can meet: a kit the undo put back is where Keep would
        // write, and Keep does not remove it.
        check(refused.getMessage().contains(" is in the way of "), refused.getMessage());
        proposal.reject();
        log.add("close the held review, " + refused.getMessage());
        check(!proposal.isOpen(), "neither way out of the held review");
      }
    }

    private void closeTheHeldReview(Proposal.Acceptance accepted) throws IOException {
      proposal.reject();
      log.add("close the held review");
      var before = accepted.files().before();
      var back = kitsOnDisk();
      if (!proposal.isOpen()) {
        for (var path : KITS)
          if (before.contains(path))
            check(back.containsKey(path), "the held review closed without " + path);
        return;
      }
      count("held review stayed open");
      check(!proposal.unrestored().isEmpty(), "the held review stayed open for no kit");
      keepAgain();
    }

    private void reopen() throws IOException {
      var open = proposal.isOpen();
      var unrestored = open ? proposal.unrestored() : List.<LeftAlone>of();
      proposal = Proposal.open(cache, site);
      log.add("reopen");
      check(open == proposal.isOpen(), "reopening changed whether a review is open");
      if (open)
        check(unrestored.equals(proposal.unrestored()), "reopening changed what is unrestored");
    }

    private void check() throws IOException {
      // Every sweep so far has had to leave the open review's checkpoint whole.
      if (proposal.isOpen() && !proposal.reopened()) {
        var files = proposal.checkpoint().orElseThrow().directory().resolve("files");
        for (var kit : held.entrySet())
          check(
              Files.exists(files.resolve(kit.getKey()))
                  && kit.getValue().equals(Files.readString(files.resolve(kit.getKey()))),
              kit.getKey() + " left the checkpoint of the open review");
      }
    }

    private void disturb() throws IOException {
      var kit = KITS.get(random.nextInt(KITS.size()));
      var file = site.resolve(kit);
      var folder = file.getParent();
      var way = Files.isSymbolicLink(folder) ? "behind a link" : "";
      switch (random.nextInt(10)) {
        case 0, 1 -> write(kit);
        case 2 -> {
          if (way.isEmpty() && Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            Files.delete(file);
            log.add("delete " + kit);
          }
        }
        case 3 -> {
          if (way.isEmpty() && Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            Files.delete(file);
            Files.createSymbolicLink(file, site.resolve("notes.txt"));
            log.add("link at " + kit);
          }
        }
        case 4, 8 -> {
          if (way.isEmpty() && Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            Files.delete(file);
            Files.createDirectories(file);
            Files.writeString(file.resolve("in.aekit"), "kit " + ++written + "\n");
            log.add("folder at " + kit);
          }
        }
        case 5 -> {
          if (way.isEmpty() && Files.exists(folder) && random.nextBoolean()) {
            delete(folder);
            Files.createSymbolicLink(folder, site.resolve("elsewhere"));
            log.add("link at the folder of " + kit);
          }
        }
        case 6, 7 -> clear(kit);
        default -> design();
      }
    }

    private void clear(String kit) throws IOException {
      var file = site.resolve(kit);
      if (Files.isSymbolicLink(file.getParent())) Files.delete(file.getParent());
      else if (Files.isSymbolicLink(file)) Files.delete(file);
      else if (Files.isDirectory(file, LinkOption.NOFOLLOW_LINKS)) delete(file);
      else return;
      log.add("clear " + kit);
    }

    private void write(String kit) throws IOException {
      if (obstructed(kit)) return;
      var file = site.resolve(kit);
      Files.createDirectories(file.getParent());
      Files.writeString(file, "kit " + ++written + "\n");
      log.add("write " + kit + " " + written);
    }

    private void design() throws IOException {
      var text = new StringBuilder("site s {\n # " + ++written + "\n");
      for (var kit : KITS)
        if (random.nextBoolean())
          text.append(" k = \"").append(kit.substring("data/".length())).append("\"\n");
      Files.writeString(site.resolve("site.ae"), text.append("}\n"));
      log.add("design");
    }

    private boolean obstructed(String kit) {
      var file = site.resolve(kit);
      return Files.isSymbolicLink(file.getParent())
          || Files.isSymbolicLink(file)
          || Files.isDirectory(file, LinkOption.NOFOLLOW_LINKS);
    }

    private Map<String, String> kitsOnDisk() throws IOException {
      var kits = new LinkedHashMap<String, String>();
      for (var kit : KITS)
        if (!obstructed(kit) && Files.isRegularFile(site.resolve(kit)))
          kits.put(kit, Files.readString(site.resolve(kit)));
      return kits;
    }

    /// A checkpoint as an earlier version wrote it holds only the kits a design names.
    private void asOlderFormat(Path manifest) throws IOException {
      var named = Files.readString(site.resolve("site.ae"));
      var text = Files.readString(manifest).replace("\"format\":3", "\"format\":2");
      for (var kit : KITS) {
        if (named.contains(kit.substring("data/".length()))) continue;
        held.remove(kit);
        text =
            text.replaceAll(
                "\\{\"path\":\"" + kit.replace(".", "\\.") + "\",\"sha256\":\"[0-9a-f]+\"},?", "");
      }
      Files.writeString(manifest, text.replace(",]", "]"));
    }

    private Set<String> contents() throws IOException {
      return stored(site);
    }

    private Set<String> stored(Path root) throws IOException {
      var found = new HashSet<String>();
      if (!Files.isDirectory(root)) return found;
      Files.walkFileTree(
          root,
          new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes)
                throws IOException {
              // Studio leaves the file it locks for a write in the site, always empty.
              if (root.relativize(file).equals(SiteWriteLock.LOCK))
                assertEquals(0, attributes.size(), "the write lock holds no text");
              else if (attributes.isRegularFile()) found.add(Files.readString(file));
              return FileVisitResult.CONTINUE;
            }
          });
      return found;
    }

    private void delete(Path folder) throws IOException {
      Files.walkFileTree(
          folder,
          new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes)
                throws IOException {
              Files.delete(file);
              return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException failure)
                throws IOException {
              Files.delete(dir);
              return FileVisitResult.CONTINUE;
            }
          });
    }

    private void count(String what) {
      seen.merge(what, 1, Integer::sum);
    }

    private void check(boolean holds, String what) {
      assertEquals(true, holds, () -> what + "\n" + String.join("\n", log));
    }
  }
}
