package org.assemblyengine.studio.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.function.Function;
import org.assemblyengine.studio.contracts.EngineFinding;
import org.assemblyengine.studio.contracts.FindingCells;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/// Every reader of a finding in an event stream takes the members a finding may have and refuses
/// any other.
class FindingReadersTest {
  private static final String PLAN = "p-1234567890abcdef";
  private static final String RECEIPT = "r-000000000001";
  private static final String EXPLANATION =
      "{\"standing\":\"warning\",\"category\":\"source\",\"summary\":\"s\",\"source\":null,"
          + "\"facts\":[],\"details\":[],\"steps\":[],\"related\":[],\"fixes\":[],"
          + "\"root\":null,\"references\":[]}";
  private static final String EVERY_MEMBER =
      "{\"code\":\"AE6019\",\"cause\":\"changed\",\"message\":\"m\",\"name\":\"n\","
          + "\"path\":\"receipts/r-000000000001\",\"line\":1,\"column\":2,"
          + "\"cells\":[[1,0,0]],\"cells_omitted\":4,"
          + "\"steps\":[{\"text\":\"t\",\"example\":\"a\"},{\"text\":\"t\",\"example\":\"b\"}],"
          + "\"explanation\":"
          + EXPLANATION
          + "}";

  /// The readers, each given the findings of a refusal and answering with what it read, or with
  /// null when it refuses the stream.
  private static Map<String, Function<String, List<EngineFinding>>> readers() {
    var readers = new LinkedHashMap<String, Function<String, List<EngineFinding>>>();
    readers.put("apply", FindingReadersTest::apply);
    readers.put("rollback", FindingReadersTest::rollback);
    readers.put("check", FindingReadersTest::check);
    readers.put("streamed command", FindingReadersTest::streamed);
    readers.put("dry run", FindingReadersTest::dryRun);
    readers.put("fetch registry", FindingReadersTest::fetchRegistry);
    readers.put("fetch snapshot", FindingReadersTest::fetchSnapshot);
    readers.put("plan", FindingReadersTest::plan);
    readers.put("render", FindingReadersTest::render);
    readers.put("receipt note", FindingReadersTest::receiptNote);
    readers.put("format", FindingReadersTest::format);
    return readers;
  }

  private static List<EngineFinding> apply(String finding) {
    var started = "\"command\":\"apply\",\"plan_id\":\"" + PLAN + "\",\"server\":\"s\"";
    var read =
        MutationEvents.parse(
            stream(started, finding),
            OptionalInt.of(1),
            MutationReview.Mode.APPLY,
            PLAN,
            "s",
            true);
    return read.status() == MutationEvents.Status.REFUSED
        ? read.reportedTerminal().findings()
        : null;
  }

  private static List<EngineFinding> rollback(String finding) {
    var started = "\"command\":\"rollback\",\"receipt_id\":\"" + RECEIPT + "\",\"server\":\"s\"";
    var read =
        MutationEvents.parse(
            stream(started, finding),
            OptionalInt.of(1),
            MutationReview.Mode.ROLLBACK,
            RECEIPT,
            "s",
            true);
    return read.status() == MutationEvents.Status.REFUSED
        ? read.reportedTerminal().findings()
        : null;
  }

  private static List<EngineFinding> check(String finding) {
    var stream =
        "{\"event\":\"started\",\"command\":\"check\",\"receipt_id\":\""
            + RECEIPT
            + "\",\"snapshot\":\"abc\"}\n{\"event\":\"finished\",\"receipt_id\":\""
            + RECEIPT
            + "\",\"verdict\":\"not_checked\",\"findings\":["
            + finding
            + "]}\n";
    return CheckEvents.parse(stream, 0, RECEIPT, "abc") instanceof CheckEvents.NotChecked read
        ? read.findings()
        : null;
  }

  private static List<EngineFinding> streamed(String finding) {
    var started = "\"command\":\"assets build\",\"game\":\"g\",\"out\":\"o\"";
    try {
      return AssetsBuild.parse(stream(started, finding), 1) instanceof EngineOutcome.Refused<?> read
          ? read.findings()
          : null;
    } catch (IllegalArgumentException refused) {
      return null;
    }
  }

  private static List<EngineFinding> dryRun(String finding) {
    var started = "\"command\":\"apply\",\"server\":\"s\",\"plan_id\":\"" + PLAN + "\"";
    return ApplyDryRunEvents.parse(stream(started, finding), 1, "s", PLAN)
            instanceof ApplyDryRunEvents.Refused read
        ? read.findings()
        : null;
  }

  private static List<EngineFinding> fetchRegistry(String finding) {
    var started = "\"command\":\"fetch registry\",\"server\":\"s\"";
    return FetchRegistryEvents.parse(stream(started, finding), 1, "s")
            instanceof FetchRegistryEvents.Refused read
        ? read.findings()
        : null;
  }

  private static List<EngineFinding> fetchSnapshot(String finding) {
    var started = "\"command\":\"fetch snapshot\",\"server\":\"s\"";
    return FetchSnapshotEvents.parse(stream(started, finding), 1, "s")
            instanceof FetchSnapshotEvents.Refused read
        ? read.findings()
        : null;
  }

  private static List<EngineFinding> plan(String finding) {
    var started = "\"command\":\"plan\",\"snapshot\":\"ab\",\"registry\":\"cd\"";
    return PlanEvents.parse(stream(started, finding), 1, "ab", "cd")
            instanceof PlanEvents.Refused read
        ? read.findings()
        : null;
  }

  private static List<EngineFinding> render(String finding) {
    var started =
        "\"command\":\"render\",\"plan_id\":\"" + PLAN + "\",\"view\":\"top\",\"image\":\"after\"";
    return RenderEvents.parse(stream(started, finding), 1, PLAN, "top", "after")
            instanceof RenderEvents.Refused read
        ? read.findings()
        : null;
  }

  private static List<EngineFinding> receiptNote(String finding) {
    var started = "\"command\":\"receipt note\",\"plan_id\":\"" + PLAN + "\"";
    return ReceiptNoteEvents.parse(stream(started, finding), 1, PLAN)
            instanceof ReceiptNoteEvents.Refused read
        ? read.findings()
        : null;
  }

  private static List<EngineFinding> format(String finding) {
    var started = "\"command\":\"fmt\",\"mode\":\"check\"";
    return FmtEvents.parse(stream(started, finding), 1) instanceof FmtEvents.Refused read
        ? read.findings()
        : null;
  }

  private static String stream(String started, String finding) {
    return "{\"event\":\"started\","
        + started
        + "}\n{\"event\":\"refused\",\"findings\":["
        + finding
        + "]}\n";
  }

  @TestFactory
  List<DynamicTest> everyReaderTakesEveryMemberAndNoOther() {
    return readers().entrySet().stream()
        .map(reader ->
            DynamicTest.dynamicTest(
                reader.getKey(),
                () -> {
                  var read = reader.getValue().apply(EVERY_MEMBER);
                  assertNotNull(read, "refused a finding with every member");
                  var finding = read.getFirst();
                  assertEquals(
                      new FindingCells(List.of(new FindingCells.Cell(1, 0, 0)), 4),
                      finding.cells());
                  assertEquals(2L, finding.column());
                  assertEquals("m", finding.message());
                  var invalid = EVERY_MEMBER.replace("\"root\":null", "\"root\":{}");
                  assertEquals(
                      null, reader.getValue().apply(invalid), "read an invalid explanation");
                  var unknown = EVERY_MEMBER.replace("\"name\"", "\"extra\":1,\"name\"");
                  assertEquals(null, reader.getValue().apply(unknown), "read an unknown member");
                }))
        .toList();
  }
}
