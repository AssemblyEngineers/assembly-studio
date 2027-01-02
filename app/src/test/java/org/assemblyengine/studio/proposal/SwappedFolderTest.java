package org.assemblyengine.studio.proposal;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.nio.file.CopyOption;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.checkpoint.CheckpointStore;
import org.assemblyengine.studio.checkpoint.FileWrites;
import org.assemblyengine.studio.cli.CheckSolve;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.contracts.DurableFiles;
import org.assemblyengine.studio.contracts.WorldFolder;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.serve.JobClient;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// Swaps a folder between one filesystem operation and the next while an accept, an undo, a redo, a
/// restore or the opening that finishes one of them runs. Nothing outside the world that was opened
/// may be written, deleted or read into it, and once the folder is back the world is either as it
/// was or as the action leaves it.
///
/// The operations are those [WorldFolder] reports. Every operation on every folder would be some
/// hundred thousand cases, so the ones that could not differ are left out:
///
/// - A swap of the world or of the folder above it stops nothing until the action's last check,
///   because the held folder moves with it. Swapped before the first operation, it therefore shows
///   every read and write by path in the whole action. Later swaps, before each change and before
///   the last operation, are for what the action does about records it no longer trusts.
/// - A folder inside the world is refused the next time it is entered. Where that leaves the world
///   depends on how many changes were made before it, so one swap of each folder between one change
///   and the next is enough.
///
/// A change is a rename, a delete, a new folder or a file opened for writing.
///
/// Windows is left out: a folder cannot be held there yet, and ASS-933 is to do it.
@org.junit.jupiter.api.condition.DisabledOnOs(org.junit.jupiter.api.condition.OS.WINDOWS)
class SwappedFolderTest {
  private static final String JOB = "a".repeat(64);
  private static final String GUARD = "sha256:" + "b".repeat(64);
  private static final String COMPONENT = "org.example.solver";
  private static final String POISON = "swapped-poison";
  private static final String ABOVE = "(above)";
  private static final String WORLD = "(world)";
  private static final Pattern RANDOM_NAME =
      Pattern.compile("(\\.solver-accept-|\\.ae-held-|\\.studio-restore-)\\d+");

  /// Nothing here is about what survives a power cut, and forcing every file takes most of the run.
  private static class Unforced implements DurableFiles.Steps {
    @Override
    public void forceFile(Path file) {}

    @Override
    public void move(Path temporary, Path target, CopyOption... options) throws IOException {
      DurableFiles.SYSTEM.move(temporary, target, options);
    }

    @Override
    public void forceFolder(Path folder) {}

    @Override
    public void force(FileChannel channel) {}
  }

  /// The two kinds of folder an accept runs in.
  enum Kind {
    SITE,
    WORLD_OF_ASSEMBLIES
  }

  /// What is put where a folder was.
  enum Swap {
    /// A link to a copy, so that a write or a delete by path lands in the copy.
    LINK,
    /// A link to a copy whose files all say something else, so that a read by path shows.
    LINK_TO_OTHER_BYTES,
    /// A copy of the folder, as restoring a backup over it would. Only for the world and above.
    COPY
  }

  /// A step of the person: something that reads or changes the world.
  interface Action {
    void run() throws IOException;
  }

  /// Opens what an action needs, without swapping anything, and returns the action.
  interface Armed {
    Action open() throws IOException;
  }

  interface Prepare {
    Armed prepare(Arena arena) throws IOException;
  }

  private static final class Crash extends Error {}

  /// One operation, how many like it came before it, and the folders there were then. A swap finds
  /// its place by the operation and that count, since a run may differ from the recorded one by an
  /// operation elsewhere.
  private record Step(String operation, int occurrence, List<String> folders) {
    boolean changes() {
      return operation.startsWith("rename ")
          || operation.startsWith("delete ")
          || operation.startsWith("mkdir ")
          || operation.startsWith("write ");
    }
  }

  /// What the person does after a refusal.
  private enum Retry {
    /// Opens the site again, as the message says, and repeats the action.
    AFTER_REOPENING,
    /// Repeats it in the same window, which is the only place an undo history lasts.
    IN_THE_SAME_WINDOW,
    /// The action was opening the site, so opening it again is the retry.
    OPENING
  }

  @TempDir Path temp;

  @ParameterizedTest
  @EnumSource(Kind.class)
  void accept(Kind kind) throws IOException {
    check(
        kind,
        Retry.AFTER_REOPENING,
        arena -> {
          return () -> {
            var proposal = arena.open();
            return () -> arena.accept(proposal);
          };
        });
  }

  @ParameterizedTest
  @EnumSource(Kind.class)
  void undo(Kind kind) throws IOException {
    check(
        kind,
        Retry.AFTER_REOPENING,
        arena -> {
          arena.accept(arena.open());
          return () -> {
            var proposal = arena.open();
            return proposal::undoSolve;
          };
        });
  }

  @ParameterizedTest
  @EnumSource(Kind.class)
  void redo(Kind kind) throws IOException {
    check(
        kind,
        Retry.IN_THE_SAME_WINDOW,
        arena ->
            () -> {
              // The history is in the window's memory, so each case makes its own.
              var proposal = arena.open();
              arena.accept(proposal);
              var decision = proposal.keepAcceptedSolve();
              proposal.replayAcceptance(decision, false);
              return () -> proposal.replayAcceptance(decision, true);
            });
  }

  @ParameterizedTest
  @EnumSource(Kind.class)
  void restore(Kind kind) throws IOException {
    check(
        kind,
        Retry.AFTER_REOPENING,
        arena -> {
          arena.accept(arena.open());
          arena.edit();
          return () -> {
            var store = arena.store();
            return store::restore;
          };
        });
  }

  @ParameterizedTest
  @EnumSource(Kind.class)
  void restoreASavedState(Kind kind) throws IOException {
    check(
        kind,
        Retry.AFTER_REOPENING,
        arena -> {
          arena.accept(arena.open());
          arena.edit();
          var rejecting = arena.store();
          rejecting.reject(rejecting.pendingRestore());
          // Looked up once: a refused attempt saves a newer state, which would be first then.
          var rejected = arena.store().savedCheckpoints().getFirst().id();
          return () -> {
            var proposal = arena.open();
            var saved = arena.store().pendingRecovery(rejected);
            return () -> proposal.recover(saved);
          };
        });
  }

  @ParameterizedTest
  @EnumSource(Kind.class)
  void openAfterAnInterruptedAccept(Kind kind) throws IOException {
    check(
        kind,
        Retry.OPENING,
        arena -> {
          var proposal = arena.open();
          crashes(() ->
              arena
                  .acceptance()
                  .accept(
                      arena.request(),
                      arena.host(proposal),
                      step -> {
                        if (step.equals("checkpointed")) throw new Crash();
                      }));
          assertTrue(Files.exists(arena.pending()));
          return () -> arena::open;
        });
  }

  @ParameterizedTest
  @EnumSource(Kind.class)
  void openAfterAnInterruptedUndo(Kind kind) throws IOException {
    check(
        kind,
        Retry.OPENING,
        arena -> {
          arena.accept(arena.open());
          arena.interrupt(() -> {
            var proposal = arena.open();
            return proposal::undoSolve;
          });
          return () -> arena::open;
        });
  }

  @ParameterizedTest
  @EnumSource(Kind.class)
  void openAfterAnInterruptedRestore(Kind kind) throws IOException {
    check(
        kind,
        Retry.OPENING,
        arena -> {
          arena.accept(arena.open());
          arena.edit();
          arena.interrupt(() -> {
            var store = arena.store();
            return store::restore;
          });
          return () -> arena::open;
        });
  }

  /// The journal Studio 0.6.x and 0.7.0 leave, written out so that a change to the writer cannot
  /// change what is read here.
  @ParameterizedTest
  @EnumSource(Kind.class)
  void openAfterAnAcceptAnEarlierStudioLeft(Kind kind) throws IOException {
    check(
        kind,
        Retry.OPENING,
        arena -> {
          arena.leaveEarlierAccept(arena.open().checkpointBeforeSolve());
          return () -> arena::open;
        });
  }

  // Plant: a finally that removes the work folder puts what stops it in place of the failure.
  @ParameterizedTest
  @EnumSource(Kind.class)
  void whatStopsTheCleanupDoesNotReplaceWhyAnAcceptStopped(Kind kind) throws IOException {
    var arena = new Arena(temp.toRealPath(), kind);
    var proposal = arena.open();
    var swapped = new AtomicBoolean();
    // The first write into the work folder puts a link where that folder was, then stops.
    Consumer<String> stop =
        operation -> {
          if (!operation.startsWith("write .solver-accept-")) return;
          if (!swapped.compareAndSet(false, true)) return;
          var work = arena.root.resolve(operation.split("[ /]")[1]);
          try {
            Files.move(work, arena.aside);
            Files.createSymbolicLink(work, arena.aside);
          } catch (IOException failure) {
            throw new UncheckedIOException(failure);
          }
          throw new Crash();
        };

    assertThrows(Crash.class, () -> watching(stop, () -> arena.accept(proposal)));

    assertTrue(swapped.get(), "The swap did not take place.");
  }

  /// A copy put where a folder was, as restoring a backup would, is an ordinary folder, so nothing
  /// refuses it on the way in. Once the last file in it has changed, only the look before a journal
  /// or a record is retired can tell.
  // Plant: without that look each action is reported done and what would redo it is gone.
  @ParameterizedTest
  @EnumSource(Kind.class)
  void aFolderReplacedOnceItsFilesAreWrittenStopsTheAction(Kind kind) throws IOException {
    var actions = new LinkedHashMap<String, Prepare>();
    actions.put(
        "accept",
        arena ->
            () -> {
              var proposal = arena.open();
              return () -> arena.accept(proposal);
            });
    actions.put(
        "undo",
        arena -> {
          arena.accept(arena.open());
          return () -> {
            var proposal = arena.open();
            return proposal::undoSolve;
          };
        });
    actions.put(
        "restore",
        arena -> {
          arena.accept(arena.open());
          arena.edit();
          return () -> {
            var store = arena.store();
            return store::restore;
          };
        });
    actions.put(
        "open after an interrupted accept",
        arena -> {
          var proposal = arena.open();
          crashes(() ->
              arena
                  .acceptance()
                  .accept(
                      arena.request(),
                      arena.host(proposal),
                      step -> {
                        if (step.equals("checkpointed")) throw new Crash();
                      }));
          return () -> arena::open;
        });
    for (var action : actions.entrySet()) {
      var folder = Files.createDirectory(temp.toRealPath().resolve(action.getKey()));
      replaceOnceWritten(new Arena(folder, kind), action.getKey(), action.getValue());
    }
  }

  private static void replaceOnceWritten(Arena arena, String name, Prepare prepare)
      throws IOException {
    var solved = arena.kind == Kind.SITE ? "data/solved" : "bay/data/solved";
    var armed = prepare.prepare(arena);
    arena.keep();
    var before = arena.files();
    var steps = record(arena, armed);
    var after = arena.files();
    int last = -1;
    for (int i = 0; i < steps.size(); i++)
      if (steps.get(i).changes() && steps.get(i).operation().matches("\\S+ " + solved + "/[^/]+"))
        last = i;
    assertTrue(last >= 0 && last + 1 < steps.size(), name + " changes nothing in " + solved);
    var next = steps.get(last + 1);

    arena.restoreKept();
    var action = armed.open();
    var seen = new int[1];
    var swapped = new AtomicBoolean();
    var replaced = arena.root.resolve(solved);
    Consumer<String> swap =
        operation -> {
          if (!normalize(operation).equals(next.operation())) return;
          if (seen[0]++ != next.occurrence()) return;
          try {
            Files.move(replaced, arena.aside);
            copy(arena.aside, replaced);
          } catch (IOException failure) {
            throw new UncheckedIOException(failure);
          }
          swapped.set(true);
        };

    assertThrows(IOException.class, () -> watching(swap, action), name);

    assertTrue(swapped.get(), name + ": the swap did not take place.");
    assertTrue(arena.unfinished(), name + ": nothing is left to finish it with.");
    delete(replaced);
    Files.move(arena.aside, replaced);
    arena.open();
    var now = arena.files();
    if (!now.equals(before)) assertSame(after, now, name + " left the world in between.");
  }

  private static void crashes(Action action) throws IOException {
    try {
      action.run();
    } catch (Crash stopped) {
      return;
    }
    throw new AssertionError("The action was not stopped.");
  }

  // The check.

  private void check(Kind kind, Retry retry, Prepare prepare) throws IOException {
    // Each worker has a world of its own, so that the cases can run beside one another.
    var workers = new ArrayList<Callable<List<String>>>();
    var cases = new ConcurrentLinkedQueue<Case>();
    var count = Math.max(2, Math.min(8, Runtime.getRuntime().availableProcessors()));
    var first = new Arena(Files.createDirectory(temp.toRealPath().resolve("0")), kind);
    var armed = prepare.prepare(first);
    first.keep();
    var before = first.files();
    var steps = record(first, armed);
    var after = first.files();
    assertFalse(before.equals(after), "The action must change the world to be checked.");
    cases.addAll(cases(steps));
    var total = cases.size();

    for (int worker = 0; worker < count; worker++) {
      var number = worker;
      workers.add(() -> {
        var arena = first;
        var own = armed;
        if (number > 0) {
          var folder = Files.createDirectory(temp.toRealPath().resolve("" + number));
          arena = new Arena(folder, kind);
          own = prepare.prepare(arena);
          arena.keep();
        }
        // The two worlds are in different folders, so what they hold differs where it names
        // its own path. Each is compared with its own.
        arena.restoreKept();
        var start = arena.files();
        record(arena, own);
        var end = arena.files();
        var failures = new ArrayList<String>();
        for (var next = cases.poll(); next != null; next = cases.poll()) {
          try {
            run(arena, own, next, steps.get(next.at()), retry, start, end);
          } catch (Exception | AssertionError failure) {
            failures.add(next + " " + steps.get(next.at()).operation() + ": " + failure);
          }
        }
        return failures;
      });
    }
    var failures = new ArrayList<String>();
    var pool = Executors.newFixedThreadPool(count);
    try {
      for (var done : pool.invokeAll(workers)) failures.addAll(done.get());
    } catch (InterruptedException | ExecutionException failure) {
      throw new AssertionError("A worker could not run its cases.", failure);
    } finally {
      pool.shutdownNow();
    }
    assertTrue(cases.isEmpty(), "Not every case ran.");
    Collections.sort(failures);
    assertEquals(
        List.of(),
        failures.stream().limit(12).toList(),
        failures.size() + " of " + total + " cases failed");
  }

  /// The swaps that can differ, as the class explains.
  private static List<Case> cases(List<Step> steps) {
    var cases = new ArrayList<Case>();
    for (var folder : List.of(ABOVE, WORLD)) {
      cases.add(new Case(0, folder, Swap.LINK_TO_OTHER_BYTES));
      for (int at = 0; at < steps.size(); at++)
        if (at == 0 || at == steps.size() - 1 || steps.get(at).changes())
          cases.add(new Case(at, folder, Swap.COPY));
    }
    var seen = new LinkedHashSet<String>();
    int changes = 0;
    for (int at = 0; at < steps.size(); at++) {
      for (var folder : targets(steps, at)) {
        if (!seen.add(changes + " " + folder)) continue;
        cases.add(new Case(at, folder, Swap.LINK));
        cases.add(new Case(at, folder, Swap.LINK_TO_OTHER_BYTES));
      }
      if (steps.get(at).changes()) changes++;
    }
    assertTrue(cases.stream().anyMatch(c -> c.folder().contains("/")), "No inner folder to swap.");
    return cases;
  }

  /// Runs the action once with nothing swapped and notes each operation and the folders there then.
  private static List<Step> record(Arena arena, Armed armed) throws IOException {
    arena.restoreKept();
    var action = armed.open();
    var steps = new ArrayList<Step>();
    var seen = new HashMap<String, Integer>();
    watching(
        operation -> {
          var name = normalize(operation);
          var occurrence = seen.merge(name, 1, Integer::sum) - 1;
          steps.add(new Step(name, occurrence, arena.folders()));
        },
        action);
    assertFalse(steps.isEmpty(), "The action reported no operation.");
    return steps;
  }

  /// The folders inside the world whose swap before step `at` can differ from one before the step
  /// ahead of it: those that have just appeared, and those either step names.
  private static List<String> targets(List<Step> steps, int at) {
    var targets = new ArrayList<String>();
    for (var folder : steps.get(at).folders()) {
      if (at == 0
          || !steps.get(at - 1).folders().contains(folder)
          || names(steps.get(at), folder)
          || names(steps.get(at - 1), folder)) targets.add(folder);
    }
    return targets;
  }

  private static boolean names(Step step, String folder) {
    var path = step.operation().substring(step.operation().indexOf(' ') + 1);
    return path.equals(folder) || path.startsWith(folder + "/");
  }

  private record Case(int at, String folder, Swap swap) {}

  private void run(
      Arena arena,
      Armed armed,
      Case swapped,
      Step step,
      Retry retry,
      Map<String, String> before,
      Map<String, String> after)
      throws IOException {
    arena.restoreKept();
    var action = armed.open();
    var swapper = new Swapper(arena, swapped, step);
    IOException refusal = null;
    try {
      watching(swapper, action);
    } catch (IOException refused) {
      refusal = refused;
    } finally {
      swapper.putBack();
    }
    assertTrue(swapper.took(), "The swap did not take place.");
    swapper.requireUntouched();
    arena.requireNothingElseOutside();

    if (retry != Retry.OPENING && refusal == null) {
      // A journal that could not be retired after the change was made waits for the next opening.
      var done = arena.files();
      done.keySet().removeIf(name -> name.contains("/solver-store-accept.pending/"));
      assertSame(after, done, "Reported as done.");
    }
    if (retry == Retry.IN_THE_SAME_WINDOW && refusal != null && arena.files().equals(before))
      watching(operation -> {}, action);
    // What a person does next: open the site again, and repeat an action that did not happen.
    arena.open();
    var now = arena.files();
    if (retry == Retry.AFTER_REOPENING && refusal != null && now.equals(before)) {
      watching(operation -> {}, armed.open());
      now = arena.files();
    }
    var state = now.equals(before) ? " (the world is as before) " : " (the world is in between) ";
    assertSame(
        after, now, state + "After " + (refusal == null ? "the action" : refusal.getMessage()));
    arena.requireNoPoison();
  }

  /// Names only the files that differ, since a whole world is too long to read.
  private static void assertSame(
      Map<String, String> expected, Map<String, String> actual, String message) {
    assertEquals(List.of(), differences(expected, actual), message);
  }

  private static List<String> differences(
      Map<String, String> expected, Map<String, String> actual) {
    var differing = new ArrayList<String>();
    var names = new TreeSet<>(expected.keySet());
    names.addAll(actual.keySet());
    for (var name : names)
      if (!Objects.equals(expected.get(name), actual.get(name)))
        differing.add(
            (expected.containsKey(name)
                    ? actual.containsKey(name) ? "changed " : "lost "
                    : "added ")
                + name);
    return differing;
  }

  private static void watching(Consumer<String> watcher, Action action) throws IOException {
    watching(new Unforced(), watcher, action);
  }

  private static void watching(DurableFiles.Steps files, Consumer<String> watcher, Action action)
      throws IOException {
    ScopedValue.where(WorldFolder.STEPS, watcher)
        .where(DurableFiles.STEPS, files)
        .<Boolean, IOException>call(() -> {
          action.run();
          return true;
        });
  }

  private static String normalize(String operation) {
    return RANDOM_NAME.matcher(operation).replaceAll("$1N");
  }

  /// Puts something else where a folder is, before one operation, and takes it away again.
  private static final class Swapper implements Consumer<String> {
    private final Arena arena;
    private final Case swapped;
    private final Step step;
    private int seen;
    private Path target;
    private Path other;
    private Map<String, String> left;

    Swapper(Arena arena, Case swapped, Step step) {
      this.arena = arena;
      this.swapped = swapped;
      this.step = step;
    }

    @Override
    public void accept(String operation) {
      if (!normalize(operation).equals(step.operation()) || seen++ != step.occurrence()) return;
      try {
        target = arena.folder(swapped.folder());
        Files.move(target, arena.aside);
        other = swapped.swap() == Swap.COPY ? target : arena.decoy;
        copy(arena.aside, other);
        if (swapped.swap() == Swap.LINK_TO_OTHER_BYTES) poison(other);
        if (other != target) Files.createSymbolicLink(target, other);
        left = tree(other);
      } catch (IOException failure) {
        throw new AssertionError("The folder could not be swapped.", failure);
      }
    }

    boolean took() {
      return left != null;
    }

    /// Nothing was written, deleted or replaced in what took the folder's place. An empty folder
    /// made on the way to creating one is the exception: Java cannot create a folder in one that is
    /// held open, so it is made by name, in a private folder, and then moved into the held one.
    void requireUntouched() throws IOException {
      if (left == null) return;
      var now = tree(arena.removed);
      var changed = new ArrayList<String>();
      for (var entry : left.entrySet())
        if (!entry.getValue().equals(now.get(entry.getKey())))
          changed.add("lost or changed " + entry.getKey());
      for (var entry : now.entrySet())
        if (!left.containsKey(entry.getKey())
            && !(entry.getValue().equals("directory") && madeByName(entry.getKey())))
          changed.add("added " + entry.getValue() + " " + entry.getKey());
      assertEquals(List.of(), changed, "Written outside the folder that was opened.");
      delete(arena.removed);
    }

    void putBack() throws IOException {
      if (left == null) return;
      if (other == target) {
        Files.move(other, arena.removed);
        Files.move(arena.aside, target);
        return;
      }
      var linked = Files.isSymbolicLink(target);
      if (linked) {
        Files.delete(target);
      } else {
        // The action removed the link. It may do so only where it had just made an empty folder.
        assertTrue(holdsNoFile(arena.aside), "The link that was put there is gone.");
      }
      Files.move(other, arena.removed);
      // Only a folder whose link is still there goes back. A private folder that the action has
      // removed since has nowhere to go.
      if (linked && Files.exists(target.getParent())) Files.move(arena.aside, target);
      else delete(arena.aside);
    }

    private static boolean holdsNoFile(Path folder) throws IOException {
      return tree(folder).values().stream().allMatch("directory"::equals);
    }

    /// Whether `path`, below what was swapped in, is a folder the action made on the way to
    /// creating one: a private folder itself, or the folder inside it when that was swapped.
    private boolean madeByName(String path) {
      return RANDOM_NAME.matcher(path).find() || staging() && path.equals("folder");
    }

    private boolean staging() {
      return RANDOM_NAME.matcher(swapped.folder().replace("N", "0")).find();
    }
  }

  // The folders and files of one case.

  /// A world or site two folders down, with the checkpoint store and everything else beside it.
  private static final class Arena implements SolverAcceptance.Host {
    private final Path temp;
    private final Kind kind;
    private final Path outer;
    private final Path root;
    private final Path checkpoints;
    private final Path aside;
    private final Path decoy;
    private final Path removed;
    private final Path kept;
    private final Invocation check;
    private final SolverOffer.Request request;
    private Proposal proposal;

    Arena(Path temp, Kind kind) throws IOException {
      this.temp = temp;
      this.kind = kind;
      outer = temp.resolve("outer");
      root = outer.resolve("world");
      checkpoints = temp.resolve("checkpoints");
      aside = temp.resolve("aside");
      decoy = temp.resolve("decoy");
      removed = temp.resolve("removed");
      kept = temp.resolve("kept");
      Files.createDirectories(root);
      Files.createDirectories(checkpoints);
      if (kind == Kind.SITE) {
        check = null;
        request = site();
      } else {
        check = checkSolve();
        request = world();
      }
    }

    private void put(String path, String text) throws IOException {
      var file = root.resolve(path);
      Files.createDirectories(file.getParent());
      Files.writeString(file, text);
    }

    private static String hash(String text) {
      return StoreDisk.hash(text.getBytes(UTF_8));
    }

    private String uri(String path) {
      return root.toUri() + path;
    }

    /// An older site: a design file, a solved file and a component's store.
    private SolverOffer.Request site() throws IOException {
      var job = ".ae/jobs/" + JOB + "/";
      var store = "data/stores/" + COMPONENT;
      put("design.ae", "old design");
      put(job + "solution", "new solved");
      put(job + "store/ground.bin", "new store");
      put(job + "store/hill/more.bin", "more store");
      put(store + "/ground.bin", "old store");
      put("data/solved/hill.answer", "old solved");
      put(SolverAcceptance.LOCK.toString(), "");
      var solved = new LinkedHashMap<String, Object>();
      solved.put("kind", "solvedFile");
      solved.put("oldUri", uri(job + "solution"));
      solved.put("newUri", uri("data/solved/hill.answer"));
      solved.put("designUri", uri("design.ae"));
      solved.put("version", null);
      solved.put("previousFingerprint", hash("old solved"));
      solved.put("designFingerprint", hash("old design"));
      solved.put("solutionFingerprint", hash("new solved"));
      var companions =
          List.of(
              companion(job, store, "ground.bin", "new store"),
              companion(job, store, "hill/more.bin", "more store"));
      var stored =
          Map.of(
              "kind",
              "solverStore",
              "directory",
              store,
              "files",
              companions,
              "designFingerprint",
              hash("old design"),
              "solutionFingerprint",
              hash("new solved"),
              "fingerprint",
              hash(Json.encode(List.of(List.of("ground.bin", hash("old store"))))));
      var result =
          Map.of(
              "job",
              JOB,
              "outcome",
              "done",
              "files",
              List.of(job + "solution", job + "store/ground.bin", job + "store/hill/more.bin"),
              "report",
              Map.of("summary", "solved", "stops", List.of()),
              "edit",
              Map.of("documentChanges", List.of(solved, stored)));
      var binding = new JobClient.Binding("design.ae", "hill", Set.of("answer"));
      return new SolverOffer.Request(
          JOB, COMPONENT, binding, JobClient.Result.ofStandalone(plain(result)));
    }

    private Map<String, Object> companion(String job, String store, String name, String text) {
      return Map.of(
          "oldUri",
          uri(job + "store/" + name),
          "path",
          name,
          "newUri",
          uri(store + "/" + name),
          "fingerprint",
          hash(text));
    }

    private static Object plain(Object value) {
      return Json.parse(Json.encode(value));
    }

    private Invocation checkSolve() throws IOException {
      var executable = temp.resolve("tools/ae");
      Files.createDirectories(executable.getParent());
      Files.writeString(
          executable,
          """
          #!/bin/sh
          cat > /dev/null
          printf '%s\\n' '{"event":"approved","fingerprint":"%s"}'
          """
              .formatted("%s", GUARD));
      assertTrue(executable.toFile().setExecutable(true));
      return CheckSolve.invocation(new Engine(executable), root, null, null);
    }

    /// A world with one assembly, a solved file in it and the assembly's table of solutions.
    private SolverOffer.Request world() throws IOException {
      var job = ".ae-world/jobs/" + JOB + "/";
      var table = ".ae-world/bindings/bay.json";
      put(".ae-world/format.json", "{\"features\":[],\"format\":2,\"world\":\"hall\"}");
      put("world.ae", "world hall {\n  language = 1\n}\n");
      put("bay/assembly.ae", "assembly bay {\n}\n");
      put("bay/front.ae", "{}");
      put("bay/data/solved/front.shape", "before");
      put(table, "before");
      put(job + "bindings.json", "{}");
      put(job + "evidence.json", "{}");
      put(job + "solution", "{}");
      var solved = new LinkedHashMap<String, Object>();
      solved.put("kind", "solvedFile");
      solved.put("oldUri", uri(job + "solution"));
      solved.put("newUri", uri("bay/data/solved/front.shape"));
      solved.put("designUri", uri("bay/front.ae"));
      solved.put("designFingerprint", hash("{}"));
      solved.put("solutionFingerprint", hash("{}"));
      solved.put("version", null);
      solved.put("previousFingerprint", hash("before"));
      var bindings = new LinkedHashMap<String, Object>();
      bindings.put("kind", "solutionBindings");
      bindings.put("oldUri", uri(job + "bindings.json"));
      bindings.put("newUri", uri(table));
      bindings.put("previousFingerprint", hash("before"));
      bindings.put("fingerprint", hash("{}"));
      var guard = Map.of("kind", "solveGuard", "job", JOB, "version", 1L, "fingerprint", GUARD);
      var result = new LinkedHashMap<String, Object>();
      result.put("job", JOB);
      result.put("outcome", "done");
      result.put("files", List.of(job + "bindings.json", job + "evidence.json", job + "solution"));
      result.put("report", Map.of("summary", "Reviewed", "stops", List.of()));
      result.put("refused", null);
      result.put("edit", Map.of("documentChanges", List.of(solved, bindings, guard)));
      var binding = new JobClient.Binding("bay/front.ae", "bay.front", Set.of("shape"));
      return new SolverOffer.Request(
          JOB,
          "test.component",
          binding,
          JobClient.Result.ofStandalone(plain(result)),
          null,
          check);
    }

    private WorldFormat format() throws IOException {
      return WorldFormat.read(root, "hall", "bay");
    }

    Proposal open() throws IOException {
      var opened =
          kind == Kind.SITE
              ? Proposal.open(checkpoints, root)
              : Proposal.open(checkpoints, format());
      proposal = opened;
      return opened;
    }

    CheckpointStore store() throws IOException {
      return kind == Kind.SITE
          ? CheckpointStore.open(checkpoints, root)
          : CheckpointStore.open(checkpoints, format(), FileWrites.ATOMIC);
    }

    SolverAcceptance acceptance() throws IOException {
      return kind == Kind.SITE ? new SolverAcceptance(root) : new SolverAcceptance(format());
    }

    SolverOffer.Request request() {
      return request;
    }

    SolverAcceptance.Host host(Proposal opened) {
      proposal = opened;
      return this;
    }

    void accept(Proposal opened) throws IOException {
      acceptance().accept(request, host(opened));
    }

    Path pending() {
      return root.resolve(kind == Kind.SITE ? ".ae" : ".ae-world")
          .resolve("solver-store-accept.pending");
    }

    /// Whether a journal or a restore record is still there.
    boolean unfinished() throws IOException {
      if (Files.exists(pending())) return true;
      try (var walk = Files.walk(checkpoints)) {
        return walk.anyMatch(path -> path.getFileName().toString().equals("restore.json"));
      }
    }

    /// Changes files a restore puts back, in a folder and in one below it.
    void edit() throws IOException {
      if (kind == Kind.SITE) {
        put("design.ae", "edited design");
        put("data/stores/" + COMPONENT + "/hill/more.bin", "edited store");
        put("data/solved/hill.answer", "edited solved");
      } else {
        put("bay/front.ae", "{\"edited\":true}");
        put("bay/data/solved/front.shape", "edited");
      }
    }

    /// Interrupts the action where opening has something to finish.
    void interrupt(Armed armed) throws IOException {
      if (kind == Kind.SITE) crashOnceRecorded(armed);
      else crashAtItsLastChange(armed);
    }

    /// Runs the action once to learn its last change of a file in the world, then again stopping
    /// just before that change, so that opening finishes a change that is partly made.
    void crashAtItsLastChange(Armed armed) throws IOException {
      // Both runs start from a fresh copy: files just written are read differently from files
      // copied back.
      var operations = new ArrayList<String>();
      keep();
      restoreKept();
      watching(operation -> operations.add(normalize(operation)), armed.open());
      restoreKept();
      int last = -1;
      for (int i = 0; i < operations.size(); i++) {
        var operation = operations.get(i);
        var path = operation.substring(operation.indexOf(' ') + 1);
        if ((operation.startsWith("rename ") || operation.startsWith("delete "))
            && !Files.isDirectory(root.resolve(path), NOFOLLOW_LINKS)
            && !operation.contains(".ae/")
            && !operation.contains(".ae-")
            && !operation.contains(".solver-")) last = i;
      }
      assertTrue(last >= 0, "The action changed no file: " + operations);
      var stop = operations.get(last);
      var before = Collections.frequency(operations.subList(0, last), stop);
      var action = armed.open();
      var seen = new int[1];
      crashes(() ->
          watching(
              operation -> {
                if (normalize(operation).equals(stop) && seen[0]++ == before) throw new Crash();
              },
              action));
    }

    /// Stops the action as soon as its restore record is first written, before it says it is about
    /// to change anything. An older site finishes a restore on opening only then. Stopped later, it
    /// reports the restore and leaves the files to the person.
    void crashOnceRecorded(Armed armed) throws IOException {
      var action = armed.open();
      var noting =
          new Unforced() {
            @Override
            public void move(Path temporary, Path target, CopyOption... options)
                throws IOException {
              super.move(temporary, target, options);
              if (target.getFileName().toString().equals("restore.json")) throw new Crash();
            }
          };
      crashes(() -> watching(noting, operation -> {}, action));
    }

    /// An accept stopped with files in place and its journal not yet marked as done, with the lock
    /// file that every accept leaves.
    void leaveEarlierAccept(String checkpoint) throws IOException {
      var lock = root.resolve(".ae/solver-store-accept.lock");
      Files.createDirectories(lock.getParent());
      if (Files.notExists(lock)) Files.createFile(lock);
      var journal = Files.createDirectory(pending());
      if (kind == Kind.SITE) {
        var store = "data/stores/" + COMPONENT;
        Files.writeString(journal.resolve("old-0"), "old solved");
        Files.writeString(journal.resolve("old-1"), "old store");
        Files.writeString(journal.resolve("new-2"), "more store");
        put("data/solved/hill.answer", "new solved");
        put(store + "/ground.bin", "new store");
        Files.createDirectory(root.resolve(store + "/hill"));
        Files.writeString(
            journal.resolve("manifest"),
            """
            {"version":2,"checkpoint":"%s","store":"%s",\
            "files":[["data/solved/hill.answer","%s"],["%s/ground.bin","%s"],\
            ["%s/hill/more.bin","absent"]],"directories":["%s/hill"]}\
            """
                .formatted(
                    checkpoint, store, hash("old solved"), store, hash("old store"), store, store));
      } else {
        Files.writeString(journal.resolve("old-0"), "before");
        Files.writeString(journal.resolve("old-1"), "before");
        put(".ae-world/bindings/bay.json", "{}");
        put("bay/data/solved/front.shape", "{}");
        Files.writeString(
            journal.resolve("manifest"),
            """
            {"version":6,"world":"hall","assembly":"bay","checkpoint":"%s","stores":[],\
            "files":[[".ae-world/bindings/bay.json","%s","%s"],\
            ["bay/data/solved/front.shape","%s","%s"]],"directories":[]}\
            """
                .formatted(checkpoint, hash("before"), hash("{}"), hash("before"), hash("{}")));
      }
    }

    // Keeping and comparing.

    /// Keeps the world and the checkpoint store, so that every case starts from them.
    void keep() throws IOException {
      delete(kept);
      Files.createDirectories(kept);
      copy(outer, kept.resolve("outer"));
      copy(checkpoints, kept.resolve("checkpoints"));
    }

    void restoreKept() throws IOException {
      delete(aside);
      delete(decoy);
      delete(removed);
      delete(outer);
      delete(checkpoints);
      copy(kept.resolve("outer"), outer);
      copy(kept.resolve("checkpoints"), checkpoints);
    }

    /// The files of the world, without locks and without what work is staged in. A refusal may
    /// leave a staged file behind in the folder that was opened, which it can no longer reach.
    Map<String, String> files() throws IOException {
      var files = tree(root);
      files
          .entrySet()
          .removeIf(entry ->
              entry.getValue().equals("directory")
                  || entry.getKey().endsWith(".lock")
                  || RANDOM_NAME.matcher(entry.getKey()).find());
      return files;
    }

    /// The folders of the world there are now, by name, with random names written alike.
    List<String> folders() {
      var folders = new LinkedHashSet<String>();
      try {
        for (var entry : tree(root).entrySet())
          if (entry.getValue().equals("directory"))
            folders.add(RANDOM_NAME.matcher(entry.getKey()).replaceAll("$1N"));
      } catch (IOException failure) {
        throw new AssertionError(failure);
      }
      return List.copyOf(folders);
    }

    Path folder(String name) throws IOException {
      if (name.equals(ABOVE)) return outer;
      if (name.equals(WORLD)) return root;
      var found = root;
      for (var part : name.split("/")) {
        if (!part.endsWith("N") || !RANDOM_NAME.matcher(part.replace("N", "0")).matches()) {
          found = found.resolve(part);
          continue;
        }
        var prefix = part.substring(0, part.length() - 1);
        try (var entries = Files.list(found)) {
          found =
              entries.filter(p -> p.getFileName().toString().startsWith(prefix)).findFirst().get();
        }
      }
      assertTrue(Files.isDirectory(found, NOFOLLOW_LINKS), "No folder to swap: " + name);
      return found;
    }

    void requireNothingElseOutside() throws IOException {
      try (var entries = Files.list(outer)) {
        assertEquals(List.of(root), entries.toList(), "Left beside the world.");
      }
      var expected = new ArrayList<>(List.of("checkpoints", "kept", "outer"));
      if (kind == Kind.WORLD_OF_ASSEMBLIES) expected.add("tools");
      try (var entries = Files.list(temp)) {
        assertEquals(
            expected,
            entries.map(p -> p.getFileName().toString()).sorted().toList(),
            "Left beside the folder above the world.");
      }
    }

    void requireNoPoison() throws IOException {
      for (var folder : List.of(root, checkpoints))
        try (var paths = Files.walk(folder)) {
          for (var path : paths.filter(p -> Files.isRegularFile(p, NOFOLLOW_LINKS)).toList())
            assertFalse(
                new String(Files.readAllBytes(path), UTF_8).contains(POISON),
                "Read from outside the folder that was opened: " + temp.relativize(path));
        }
    }

    // The accept's host.

    @Override
    public Proposal worldProposal() {
      return proposal;
    }

    @Override
    public Invocation checkInvocation() {
      return check;
    }

    @Override
    public Map<String, SolverAcceptance.Buffer> openBuffers() {
      return Map.of();
    }

    @Override
    public SolverAcceptance.Buffer buffer(Path design) {
      return null;
    }

    @Override
    public boolean current() {
      return true;
    }

    @Override
    public String checkpoint() throws IOException {
      return proposal.checkpointBeforeSolve();
    }

    @Override
    public void checkpointRolledBack(String before) throws IOException {
      proposal.checkpointRolledBack(before);
    }

    @Override
    public void checkpointAccepted(List<SolverOffer> accepted) throws IOException {
      proposal.checkpointAcceptedSolve(accepted);
    }
  }

  private static Map<String, String> tree(Path root) throws IOException {
    var entries = new TreeMap<String, String>();
    if (!Files.exists(root, NOFOLLOW_LINKS)) return entries;
    try (Stream<Path> walk = Files.walk(root)) {
      for (var path : (Iterable<Path>) walk::iterator) {
        var name = root.relativize(path).toString();
        if (name.isEmpty()) continue;
        if (Files.isSymbolicLink(path)) entries.put(name, "link");
        else if (Files.isDirectory(path, NOFOLLOW_LINKS)) entries.put(name, "directory");
        else entries.put(name, "file " + StoreDisk.hash(Files.readAllBytes(path)));
      }
    }
    return entries;
  }

  private static void copy(Path source, Path target) throws IOException {
    try (var walk = Files.walk(source)) {
      for (var path : walk.toList())
        Files.copy(
            path,
            target.resolve(source.relativize(path)),
            StandardCopyOption.COPY_ATTRIBUTES,
            NOFOLLOW_LINKS);
    }
  }

  private static void poison(Path folder) throws IOException {
    try (var walk = Files.walk(folder)) {
      for (var path : walk.filter(p -> Files.isRegularFile(p, NOFOLLOW_LINKS)).toList())
        Files.writeString(path, POISON + " " + folder.relativize(path));
    }
  }

  private static void delete(Path folder) throws IOException {
    if (!Files.exists(folder, NOFOLLOW_LINKS)) return;
    try (var walk = Files.walk(folder)) {
      for (var path : walk.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(path);
    }
  }
}
