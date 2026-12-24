package org.assemblyengine.studio.serve;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.assemblyengine.studio.json.Json;
import org.junit.jupiter.api.Test;

class ExactNumberTest {
  @Test
  void engineRangeCasesUseExactComparisonAndPreserveCanonicalForm() {
    for (var fixture : ToolGestureFixtures.cases("ranges")) {
      var request = Json.object(Json.object(fixture.get("input")).get("request"));
      var expected = Json.object(fixture.get("expected"));
      String id = (String) fixture.get("id");
      if (expected.containsKey("ranges")) {
        var ranges = Json.array(expected.get("ranges"));
        var value = Json.object(Json.object(ranges.getFirst()).get("value"));
        var from = ExactNumber.parse((String) request.get("from"));
        var to = ExactNumber.parse((String) request.get("to"));
        assertEquals(value.get("from"), from.canonical(), id);
        assertEquals(value.get("to"), to.canonical(), id);
        assertTrue(from.compareTo(to) <= 0, id);
      } else if (expected.containsKey("error")) {
        var error = Json.object(expected.get("error"));
        if ("Invalid number".equals(error.get("message"))) {
          String endpoint = (String) Json.object(error.get("data")).get("endpoint");
          assertThrows(
              IllegalArgumentException.class,
              () -> ExactNumber.parse((String) request.get(endpoint)),
              id);
        } else if ("Reversed range".equals(error.get("message"))) {
          assertTrue(
              ExactNumber.parse((String) request.get("from"))
                      .compareTo(ExactNumber.parse((String) request.get("to")))
                  > 0,
              id);
        }
      }
    }
  }

  @Test
  void digitLimitsApplyBeforeReductionAndZeroHasNoSign() {
    assertEquals("0.5", ExactNumber.parse("0.5" + "0".repeat(255)).canonical());
    assertThrows(IllegalArgumentException.class, () -> ExactNumber.parse("0.5" + "0".repeat(256)));
    String numerator = "1" + "0".repeat(255);
    assertEquals("1/1", ExactNumber.parse(numerator + "/" + numerator).canonical());
    String tooMany = numerator + "0";
    assertThrows(IllegalArgumentException.class, () -> ExactNumber.parse(tooMany + "/" + tooMany));
    for (String invalid :
        List.of(
            "-0",
            "-0/5",
            "-0.0",
            ".5",
            "5.",
            "+1",
            "1/-2",
            "1/02",
            "1 / 2",
            "1e3",
            "",
            "0.1234567890123456789012"))
      assertThrows(IllegalArgumentException.class, () -> ExactNumber.parse(invalid), invalid);
    assertEquals("2.0", ExactNumber.parse("2.000").canonical());
    assertEquals("2/1", ExactNumber.parse("4/2").canonical());
    assertEquals("0/1", ExactNumber.parse("0/5").canonical());
    assertEquals("2", ExactNumber.parse("2").canonical());
  }

  @Test
  void movingByWholeStepsKeepsTheSpelling() {
    assertEquals("4", ExactNumber.parse("3").plus(1).canonical());
    assertEquals("-1", ExactNumber.parse("0").plus(-1).canonical());
    assertEquals("13/2", ExactNumber.parse("11/2").plus(1).canonical());
    assertEquals("-1/2", ExactNumber.parse("1/2").plus(-1).canonical());
    assertEquals("0.5", ExactNumber.parse("-0.5").plus(1).canonical());
    assertEquals("0.0", ExactNumber.parse("1.0").plus(-1).canonical());
    var last = ExactNumber.parse(Long.toString(Long.MAX_VALUE));
    assertThrows(IllegalArgumentException.class, () -> last.plus(1));
  }
}
