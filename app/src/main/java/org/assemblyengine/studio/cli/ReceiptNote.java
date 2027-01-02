package org.assemblyengine.studio.cli;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.OptionalInt;
import java.util.regex.Pattern;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.artifacts.InspectionRecordInspection;
import org.assemblyengine.studio.artifacts.InspectionRecordInspection.Render;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.jspecify.annotations.Nullable;

/** Runs a bounded receipt note command through the process adapter. */
public final class ReceiptNote {
  private static final Pattern INSPECTOR_NAME = Pattern.compile("[a-z][a-z0-9_-]{0,63}");
  private static final String UNCERTAIN =
      "The local inspection record may have been partially changed. Inspect it before retrying.";
  private final ProcessRunner runner = new ProcessRunner(ProcessRunner.EVENTS_LIMIT);

  private final List<Render> reviewed;

  public ReceiptNote() {
    this(List.of());
  }

  /// World notes need the exact images the person selected, in the record's canonical order.
  public ReceiptNote(List<Render> reviewed) {
    this.reviewed = reviewed.stream().sorted(Comparator.comparing(Render::file)).toList();
  }

  /// Whether the Engine's inspection record accepts this exact value for `--by`.
  public static boolean isInspectorName(String name) {
    return name != null && INSPECTOR_NAME.matcher(name).matches();
  }

  public static Invocation invocation(
      Path executable, Path site, String plan, String by, List<String> renders) {
    return invocation(executable, site, plan, by, renders, false);
  }

  public static Invocation invocation(
      Path executable, Path site, String plan, String by, List<String> renders, boolean rollback) {
    return invocation(executable, site, plan, by, renders, rollback, null);
  }

  public static Invocation invocation(
      Path executable,
      Path site,
      String plan,
      String by,
      List<String> renders,
      boolean rollback,
      WorldInspection.@Nullable World world) {
    validate(plan, by, renders, rollback, world != null);
    var args = new ArrayList<>(List.of("--json", "receipt", "note", plan));
    if (rollback) args.add("--rollback");
    args.addAll(List.of("--by", by));
    for (String render : renders) {
      args.add("--render");
      args.add(render);
    }
    return new Invocation(executable, site, args).inWorld(world);
  }

  public void cancel() {
    runner.cancel();
  }

  public CommandReport run(Invocation invocation) {
    if (SwingUtilities.isEventDispatchThread())
      return invalid("run must not execute on the event dispatch thread.");
    if (invocation == null) return invalid("Choose a command before running.");
    List<String> args = invocation.arguments();
    boolean rollback = args.size() > 4 && args.get(4).equals("--rollback");
    int byOption = rollback ? 5 : 4;
    if (!matchesCommand(args, byOption))
      return refused(invocation, "arguments must match the fixed receipt note command.");
    var renders = new ArrayList<String>();
    for (int i = byOption + 2; i < args.size(); i += 2) {
      if (!args.get(i).equals("--render"))
        return refused(invocation, "arguments must match the fixed receipt note command.");
      renders.add(args.get(i + 1));
    }
    try {
      validate(args.get(3), args.get(byOption + 1), renders, rollback, invocation.world() != null);
    } catch (IllegalArgumentException e) {
      CommandLog.refused(invocation, "an argument is not valid.");
      return invalid(e.getMessage());
    }
    String invalid = CommandSupport.validatePaths(invocation);
    if (invalid != null) return refused(invocation, invalid);
    var expected = invocation.world();
    if (expected == null) return report(runner.run(invocation), args.get(3), rollback);
    return runWorld(invocation, expected, args.get(3), args.get(byOption + 1), renders, rollback);
  }

  private static boolean matchesCommand(List<String> args, int byOption) {
    return args.size() >= byOption + 4
        && (args.size() - byOption) % 2 == 0
        && args.subList(0, 3).equals(List.of("--json", "receipt", "note"))
        && args.get(byOption).equals("--by");
  }

  private CommandReport runWorld(
      Invocation invocation,
      WorldInspection.World expected,
      String plan,
      String reviewer,
      List<String> renders,
      boolean rollback) {
    ProcessRunner.Result result = null;
    try {
      var current = PlanGeneration.inspectWorld(new WorldInspect(), invocation, expected, true);
      var manifest = PlanInspection.inspect(current.format(), plan).manifest();
      if (manifest == null
          || renders.stream().anyMatch(path -> !path.startsWith(manifest.worldRenderDirectory())))
        return refused(invocation, "Choose renders from the selected world plan.");
      if (!matchesImages(current, renders))
        return refused(
            invocation,
            "The inspected renders changed. Look at them again before saving the record.");
      result = runner.scoped(invocation, current, null);
      var report = report(result, plan, rollback, invocation.store());
      if (result instanceof ProcessRunner.Completed completed
          && ReceiptNoteEvents.parse(completed.stdout(), 0, plan, rollback, invocation.store())
              instanceof ReceiptNoteEvents.Finished) {
        if (!published(current, manifest, reviewer, rollback)) {
          CommandLog.unverified(invocation);
          return CommandSupport.uncertainWrites(
              new CommandReport(
                  "Studio couldn’t verify the saved inspection record.",
                  report.stdout(),
                  report.stderr(),
                  report.lifecycle(),
                  null),
              UNCERTAIN);
        }
      }
      return report;
    } catch (IOException | SecurityException | IllegalArgumentException failure) {
      CommandLog.failed(invocation, result, failure, false);
      return invalid(CommandSupport.message(failure));
    }
  }

  private boolean matchesImages(WorldInspection.World world, List<String> renders) {
    return reviewed.stream().map(Render::file).toList().equals(renders.stream().sorted().toList())
        && reviewed.stream()
            .allMatch(image ->
                InspectionRecordInspection.worldImageFingerprint(world.format(), image.file())
                    .filter(image.hash()::equals)
                    .isPresent());
  }

  private boolean published(
      WorldInspection.World world,
      PlanInspection.Manifest manifest,
      String reviewer,
      boolean rollback) {
    var plan = manifest.planId();
    var inspection =
        rollback
            ? InspectionRecordInspection.inspectRollback(world.format(), plan)
            : InspectionRecordInspection.inspect(world.format(), plan);
    var record = inspection.record();
    return record != null
        && record.by().equals(reviewer)
        && manifest.provenance() != null
        && record.snapshot().equals(manifest.provenance().snapshot())
        && record.renders().equals(reviewed);
  }

  static CommandReport report(ProcessRunner.Result result, String plan) {
    return report(result, plan, false);
  }

  static CommandReport report(ProcessRunner.Result result, String plan, boolean rollback) {
    return report(result, plan, rollback, ".ae");
  }

  private static CommandReport report(
      ProcessRunner.Result result, String plan, boolean rollback, String store) {
    var report =
        CommandSupport.report(
            result, (stdout, exit) -> fromEvents(stdout, exit, plan, rollback, store));
    return !result.lifecycle().releaseBlocked()
            && (result instanceof ProcessRunner.Completed
                || result instanceof ProcessRunner.Nonzero)
        ? report
        : CommandSupport.uncertainWrites(report, UNCERTAIN);
  }

  private static CommandReport fromEvents(
      String stdout, int exit, String plan, boolean rollback, String store) {
    var parsed = ReceiptNoteEvents.parse(stdout, exit, plan, rollback, store);
    String summary;
    if (parsed instanceof ReceiptNoteEvents.Finished finished)
      summary =
          "Inspection saved: "
              + finished.path()
              + ". This records your review only; it does not prove what is in the world now.";
    else if (parsed instanceof ReceiptNoteEvents.Refused refused) {
      var text =
          new StringBuilder("Recording the inspected renders was refused: ")
              .append(refused.findings().size())
              .append(" findings.");
      CommandSupport.appendFindings(text, refused.findings());
      summary = text.toString();
    } else if (parsed instanceof ReceiptNoteEvents.EngineFailure failure)
      summary = "Engine error (" + failure.invariant() + "): " + failure.message();
    else if (parsed instanceof ReceiptNoteEvents.IoFailure failure)
      summary = "File error at " + failure.path() + ": " + failure.message();
    else if (parsed instanceof ReceiptNoteEvents.Invalid invalid)
      summary = "The engine returned an unreadable result: " + invalid.reason();
    else summary = "Invalid: unsupported receipt note event result.";
    var report =
        new CommandReport(
            summary + CommandSupport.exitSuffix(OptionalInt.of(exit)),
            stdout,
            "",
            ProcessRunner.Lifecycle.notLaunched(),
            null,
            switch (parsed) {
              case ReceiptNoteEvents.Finished ignored -> "Inspection record saved.";
              case ReceiptNoteEvents.Invalid ignored ->
                  "Studio couldn’t read the result. The inspection record may have changed.";
              default -> "The inspection record could not be saved.";
            });
    return parsed instanceof ReceiptNoteEvents.Finished
        ? report
        : CommandSupport.uncertainWrites(report, UNCERTAIN);
  }

  /// For a reason in Studio's own words, which the log can take as it is.
  private static CommandReport refused(Invocation invocation, String reason) {
    CommandLog.refused(invocation, reason);
    return invalid(reason);
  }

  private static CommandReport invalid(@Nullable String message) {
    return new CommandReport("Invalid: " + message, "", "");
  }

  private static void validate(
      String plan, String by, List<String> renders, boolean rollback, boolean world) {
    if (plan == null || !plan.matches("p-[0-9a-f]{16}"))
      throw new IllegalArgumentException("invalid plan ID.");
    if (!isInspectorName(by)) throw new IllegalArgumentException("invalid inspector name.");
    if (renders == null || renders.isEmpty())
      throw new IllegalArgumentException("at least one render is required.");
    var seen = new HashSet<String>();
    var root =
        world
            ? (renders.getFirst() != null
                    && renders.getFirst().startsWith(".ae-world/history/legacy/")
                ? ".ae-world/history/legacy"
                : ".ae-world")
            : ".ae";
    for (String render : renders) {
      if (render == null
          || !render.matches(
              java.util.regex.Pattern.quote(root)
                  + "/plans/"
                  + plan
                  + "/renders/"
                  + (world ? "(iso|top)" : "[a-z][a-z0-9_]*")
                  + "\\."
                  + (rollback ? "before" : "(after|before|change)")
                  + "\\.png")
          || !seen.add(render))
        throw new IllegalArgumentException("renders must be distinct eligible paths for the plan.");
    }
  }
}
