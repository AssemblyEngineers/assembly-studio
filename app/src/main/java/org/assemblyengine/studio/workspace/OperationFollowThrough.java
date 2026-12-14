package org.assemblyengine.studio.workspace;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import org.assemblyengine.studio.cli.CheckEvents;
import org.assemblyengine.studio.cli.CheckEvidence;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.FetchWorld;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.MutationReview;

/// Carries a reviewed Apply or Roll back through to what can be shown about its result: the world
/// read again with the reads the review listed, then each Apply receipt checked against that read.
///
/// The builder's confirmation of the review covered those reads, so they run without a second
/// question, and only they: a retry runs the same frozen commands for the same server, and a check
/// that failed is retried alone, with no new read. A read that fails is never told as a failed
/// write. Nothing here changes the world; the reads write only into the site's `.ae` folder and a
/// check reads saved files.
final class OperationFollowThrough {
  enum Phase {
    /// The command finished and the builder chose to read the world later.
    DEFERRED,
    REFRESHING,
    READ_FAILED,
    VERIFYING,
    CHECK_FAILED,
    MATCH,
    DIFFERENCES,
    INCOMPLETE,
    /// A roll back's world was read again; Check takes Apply receipts only.
    ROLLED_BACK
  }

  /// What the review froze and the command reported.
  ///
  /// @param apply whether it was an Apply, as against a Roll back
  /// @param server the server's name, for the sentences
  /// @param reads the snapshot and block list reads the review showed, in order
  /// @param receipts the receipts the command reported, in stage order
  /// @param executable the engine that ran the command, which runs the checks
  /// @param site the site's folder
  record Operation(
      boolean apply,
      String server,
      List<Invocation> reads,
      List<String> receipts,
      Path executable,
      Path site,
      String plan,
      String baseline,
      MutationReview.ReadTarget target) {
    Operation(
        boolean apply,
        String server,
        List<Invocation> reads,
        List<String> receipts,
        Path executable,
        Path site) {
      this(apply, server, reads, receipts, executable, site, null, null, null);
    }

    Operation {
      reads = List.copyOf(reads);
      receipts = List.copyOf(new java.util.LinkedHashSet<>(receipts));
      Objects.requireNonNull(server);
      Objects.requireNonNull(executable);
      Objects.requireNonNull(site);
    }
  }

  /// Where an operation is, with what is still to be checked.
  ///
  /// @param snapshot the digest of the read made for this operation, or null before it
  /// @param unchecked the Apply receipts still to be checked against it
  /// @param text the sentence the status and the Run drawer give
  record State(
      Operation operation,
      Phase phase,
      String snapshot,
      List<String> unchecked,
      List<String> differences,
      String text) {
    State(Operation operation, Phase phase, String snapshot, List<String> unchecked, String text) {
      this(operation, phase, snapshot, unchecked, List.of(), text);
    }

    boolean waitingForRegistry() {
      return snapshot != null && (phase == Phase.READ_FAILED || phase == Phase.REFRESHING);
    }

    List<Invocation> outstandingReads() {
      if (waitingForRegistry()) return List.of(operation.reads().getLast());
      return snapshot == null ? operation.reads() : List.of();
    }

    State {
      unchecked = List.copyOf(unchecked);
      differences = List.copyOf(differences);
    }
  }

  record ReadResult(String snapshot, boolean complete) {}

  /// Runs the reads and checks, and answers on the event thread.
  interface Runner {
    /// A staged snapshot keeps the original pair for validation. Only its block list may run.
    void read(List<Invocation> reads, String staged, Consumer<ReadResult> done);

    /// @param done what the check reported, or null when it did not report a result
    void check(Invocation check, Consumer<CheckEvents.Result> done);
  }

  private final Runner runner;
  private final Consumer<State> changed;
  private State state;

  OperationFollowThrough(Runner runner, Consumer<State> changed) {
    this.runner = Objects.requireNonNull(runner);
    this.changed = Objects.requireNonNull(changed);
  }

  State state() {
    return state;
  }

  /// Takes over a command the engine reported finished.
  ///
  /// @param refresh whether the review's reads are to run now
  void completed(Operation operation, boolean refresh) {
    if (operation.reads().isEmpty()) {
      set(
          operation,
          Phase.INCOMPLETE,
          null,
          List.of(),
          List.of(),
          finished(operation) + " No follow-up read was reviewed. Open Fetch world to review one.");
    } else if (refresh) refresh(operation, null);
    else
      set(
          operation,
          Phase.DEFERRED,
          null,
          outstanding(operation),
          List.of(),
          finished(operation)
              + " Verification is pending. Check completed operation shows the reads for review.");
  }

  /// Why [#resume] cannot run now, or null.
  String unavailableReason() {
    if (state == null) return "No completed operation is waiting to be checked.";
    return switch (state.phase()) {
      case REFRESHING, VERIFYING -> "The operation is being checked.";
      case DEFERRED, READ_FAILED, CHECK_FAILED, INCOMPLETE ->
          state.phase() == Phase.INCOMPLETE && state.unchecked().isEmpty()
              ? "Nothing more can be checked for this operation."
              : null;
      case MATCH, DIFFERENCES, ROLLED_BACK -> "The last operation has been checked.";
    };
  }

  /// Runs only what is outstanding: the reads when none finished, else the checks not yet made.
  void resume() {
    if (unavailableReason() != null) return;
    var operation = state.operation();
    if (state.snapshot() == null || state.waitingForRegistry())
      refresh(operation, state.snapshot());
    else verify(operation, state.snapshot(), state.unchecked(), state.differences());
  }

  private static String finished(Operation operation) {
    return (operation.apply() ? "Applied" : "Rolled back") + " on " + operation.server() + ".";
  }

  private static List<String> outstanding(Operation operation) {
    return operation.apply() ? operation.receipts() : List.of();
  }

  private void refresh(Operation operation, String staged) {
    var refreshing =
        set(
            operation,
            Phase.REFRESHING,
            staged,
            outstanding(operation),
            List.of(),
            staged == null
                ? "Reading the world on " + operation.server() + " again."
                : "Reading the block list for the saved snapshot.");
    var target = operation.target();
    if (target == null) {
      read(refreshing);
      return;
    }
    var config = Path.of(operation.reads().getFirst().arguments().get(4));
    Thread.startVirtualThread(() -> {
      boolean matches = target.matches(operation.executable(), operation.site(), config);
      javax.swing.SwingUtilities.invokeLater(() -> {
        if (state != refreshing) return;
        if (matches) read(refreshing);
        else
          set(
              operation,
              Phase.INCOMPLETE,
              null,
              List.of(),
              List.of(),
              finished(operation)
                  + " The engine or servers file has changed. Open Fetch world to review"
                  + " the current target.");
      });
    });
  }

  private void read(State refreshing) {
    var operation = refreshing.operation();
    var target = operation.target();
    var reads =
        target == null
            ? operation.reads()
            : operation.reads().stream().map(read -> read.withReadTarget(target)).toList();
    runner.read(
        reads,
        refreshing.snapshot(),
        result -> {
          if (state != refreshing) return;
          String snapshot = result.snapshot();
          boolean valid = snapshot != null && snapshot.matches("[0-9a-f]{64}");
          if (!result.complete()
              || !valid
              || refreshing.snapshot() != null && !refreshing.snapshot().equals(snapshot)) {
            String staged =
                refreshing.snapshot() != null ? refreshing.snapshot() : valid ? snapshot : null;
            set(
                operation,
                Phase.READ_FAILED,
                staged,
                outstanding(operation),
                List.of(),
                staged != null
                    ? finished(operation)
                        + " Snapshot saved. Verification is pending. Retry the block list read."
                    : finished(operation)
                        + " Studio couldn’t refresh the world. Verification is pending."
                        + " Check completed operation reviews both the world snapshot and block list reads again.");
            return;
          }
          if (!operation.apply()) {
            set(
                operation,
                Phase.ROLLED_BACK,
                snapshot,
                List.of(),
                List.of(),
                "Rollback finished and the world was read again. Studio can’t compare the"
                    + " original blocks. Check takes Apply receipts only.");
            return;
          }
          verify(operation, snapshot, operation.receipts(), List.of());
        });
  }

  private void verify(
      Operation operation, String snapshot, List<String> receipts, List<String> differences) {
    if (receipts.isEmpty()) {
      set(
          operation,
          Phase.INCOMPLETE,
          snapshot,
          List.of(),
          differences,
          finished(operation) + " The world was read again. There is no saved receipt to check.");
      return;
    }
    verify(
        operation, snapshot, receipts, 0, new ArrayList<>(), new ArrayList<>(differences), false);
  }

  private void verify(
      Operation operation,
      String snapshot,
      List<String> receipts,
      int at,
      List<String> unchecked,
      List<String> differences,
      boolean failed) {
    if (at == receipts.size()) {
      finish(operation, snapshot, unchecked, differences, failed);
      return;
    }
    var id = receipts.get(at);
    var outstanding = new ArrayList<>(unchecked);
    outstanding.addAll(receipts.subList(at, receipts.size()));
    var checking =
        set(
            operation,
            Phase.VERIFYING,
            snapshot,
            outstanding,
            differences,
            "Checking receipt " + CommandDefaults.shortId(id) + ".");
    Invocation check;
    try {
      check = CheckEvidence.invocation(operation.executable(), operation.site(), id, snapshot);
      if (operation.target() != null) check = check.with(new Engine(operation.executable()));
    } catch (IllegalArgumentException unusable) {
      unchecked.add(id);
      verify(operation, snapshot, receipts, at + 1, unchecked, differences, true);
      return;
    }
    runner.check(
        check,
        result -> {
          if (state != checking) return;
          boolean didFail =
              switch (result) {
                case CheckEvents.Landed landed -> !matchesPlan(operation, landed.planId());
                case CheckEvents.Differs differs -> !matchesPlan(operation, differs.planId());
                case CheckEvents.NotChecked ignored -> false;
                case null, default -> true;
              };
          if (!didFail && result instanceof CheckEvents.Differs) differences.add(id);
          else if (didFail
              || !(result instanceof CheckEvents.Landed landed && landed.cellsClaimed() == null))
            unchecked.add(id);
          verify(operation, snapshot, receipts, at + 1, unchecked, differences, failed || didFail);
        });
  }

  private static boolean matchesPlan(Operation operation, String reported) {
    return operation.plan() == null || operation.plan().equals(reported);
  }

  private void finish(
      Operation operation,
      String snapshot,
      List<String> unchecked,
      List<String> differences,
      boolean failed) {
    int total = operation.receipts().size();
    String read = " snapshot " + CommandDefaults.shortId(snapshot);
    var text = new StringBuilder(finished(operation));
    if (!differences.isEmpty())
      text.append(" ")
          .append(differences.size())
          .append(" of ")
          .append(total)
          .append(total == 1 ? " receipt differs" : " receipts differ")
          .append(" from")
          .append(read)
          .append(". Open the check in Run for the cells.");
    if (!unchecked.isEmpty()) {
      text.append(" ")
          .append(unchecked.size())
          .append(" of ")
          .append(total)
          .append(total == 1 ? " receipt was" : " receipts were")
          .append(" not checked against")
          .append(read)
          .append(". Open the check in Run for the reason.");
      if (failed) text.append(" Check completed operation retries the outstanding checks.");
    }
    var phase =
        failed
            ? Phase.CHECK_FAILED
            : !unchecked.isEmpty()
                ? Phase.INCOMPLETE
                : !differences.isEmpty() ? Phase.DIFFERENCES : Phase.MATCH;
    set(
        operation,
        phase,
        snapshot,
        unchecked,
        differences,
        phase == Phase.MATCH
            ? "Applied and verified on "
                + operation.server()
                + ". "
                + (total == 1 ? "The receipt matches" : "All " + total + " receipts match")
                + read
                + "."
            : text.toString());
  }

  /// Whether a state still has work Check completed operation can do, and so is kept for the next
  /// time the site opens.
  static boolean pending(State state) {
    return switch (state.phase()) {
      case DEFERRED, READ_FAILED, CHECK_FAILED, REFRESHING, VERIFYING -> true;
      case INCOMPLETE -> !state.unchecked().isEmpty();
      case MATCH, DIFFERENCES, ROLLED_BACK -> false;
    };
  }

  /// Takes back what an earlier session left pending, showing it without running anything: a
  /// network command never resumes on startup, and the reads are confirmed again before they run.
  void restore(State saved) {
    var phase =
        switch (saved.phase()) {
          case REFRESHING -> Phase.READ_FAILED;
          case VERIFYING -> Phase.CHECK_FAILED;
          default -> saved.phase();
        };
    var operation = saved.operation();
    if ((saved.snapshot() == null || saved.waitingForRegistry())
        && (operation.target() == null || operation.reads().isEmpty())) {
      set(
          operation,
          Phase.INCOMPLETE,
          null,
          List.of(),
          List.of(),
          finished(operation)
              + " Open Fetch world to review a new read for this earlier operation.");
      return;
    }
    set(
        operation,
        phase,
        saved.snapshot(),
        saved.unchecked(),
        saved.differences(),
        (operation.apply() ? "Applied" : "Rolled back")
            + " on "
            + operation.server()
            + " in an earlier session. Verification is pending: Check completed operation shows"
            + " what it runs.");
  }

  static String encode(State state) {
    var operation = state.operation();
    var reads = new ArrayList<Object>();
    for (var read : operation.reads())
      reads.add(
          java.util.Map.of(
              "executable", read.executable().toString(),
              "directory", read.directory().toString(),
              "arguments", read.arguments()));
    var root = new java.util.LinkedHashMap<String, Object>();
    root.put("version", 1L);
    root.put("phase", state.phase().name());
    root.put("apply", operation.apply());
    root.put("server", operation.server());
    root.put("executable", operation.executable().toString());
    root.put("site", operation.site().toString());
    root.put("receipts", operation.receipts());
    root.put("reads", reads);
    if (operation.plan() != null) root.put("plan", operation.plan());
    if (operation.baseline() != null) root.put("baseline", operation.baseline());
    if (operation.target() != null) {
      root.put("engine_digest", operation.target().executableDigest());
      root.put("servers_digest", operation.target().configurationDigest());
    }
    if (state.snapshot() != null) root.put("snapshot", state.snapshot());
    root.put("unchecked", state.unchecked());
    root.put("differences", state.differences());
    return org.assemblyengine.studio.json.Json.encode(root) + "\n";
  }

  /// The saved state of `site`, or null when the text is not one this version wrote for it.
  static State decode(String text, Path site) {
    try {
      var root =
          org.assemblyengine.studio.json.Json.object(
              org.assemblyengine.studio.json.Json.parse(text));
      if (!Long.valueOf(1).equals(root.get("version"))) return null;
      var saved = Path.of((String) root.get("site"));
      if (!saved.equals(site)) return null;
      boolean reviewedTarget = root.containsKey("engine_digest");
      var reads = decodeReads(root.get("reads"), reviewedTarget);
      var operation =
          new Operation(
              (Boolean) root.get("apply"),
              (String) root.get("server"),
              reads,
              strings(root.get("receipts")),
              Path.of((String) root.get("executable")),
              saved,
              (String) root.get("plan"),
              (String) root.get("baseline"),
              reviewedTarget
                  ? new MutationReview.ReadTarget(
                      (String) root.get("engine_digest"), (String) root.get("servers_digest"))
                  : null);
      if (!reads.isEmpty()) {
        var first = reads.getFirst();
        if (!first.directory().equals(saved)
            || !first.executable().equals(operation.executable())
            || !first.arguments().get(6).equals(operation.server())) return null;
      }
      if (root.get("snapshot") != null && !((String) root.get("snapshot")).matches("[0-9a-f]{64}"))
        return null;
      var unchecked = strings(root.get("unchecked"));
      var differences =
          root.containsKey("differences") ? strings(root.get("differences")) : List.<String>of();
      if (!operation.receipts().containsAll(unchecked)
          || !operation.receipts().containsAll(differences)
          || !java.util.Collections.disjoint(unchecked, differences)) return null;
      return new State(
          operation,
          Phase.valueOf((String) root.get("phase")),
          (String) root.get("snapshot"),
          unchecked,
          differences,
          "");
    } catch (RuntimeException unreadable) {
      return null;
    }
  }

  private static List<Invocation> decodeReads(Object value, boolean reviewedTarget) {
    var reads = new ArrayList<Invocation>();
    for (var item : org.assemblyengine.studio.json.Json.array(value)) {
      var read = org.assemblyengine.studio.json.Json.object(item);
      var executable = Path.of((String) read.get("executable"));
      reads.add(
          new Invocation(
              executable,
              Path.of((String) read.get("directory")),
              strings(read.get("arguments")),
              reviewedTarget ? new Engine(executable) : null));
    }
    if (!reads.isEmpty()) FetchWorld.validate(reads);
    return reads;
  }

  private static List<String> strings(Object value) {
    var list = new ArrayList<String>();
    for (var item : org.assemblyengine.studio.json.Json.array(value)) list.add((String) item);
    return list;
  }

  private State set(
      Operation operation,
      Phase phase,
      String snapshot,
      List<String> unchecked,
      List<String> differences,
      String text) {
    var next = new State(operation, phase, snapshot, unchecked, differences, text);
    state = next;
    changed.accept(next);
    return next;
  }
}
