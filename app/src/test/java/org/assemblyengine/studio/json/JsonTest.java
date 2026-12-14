package org.assemblyengine.studio.json;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

class JsonTest {
  @Test
  void objectsKeepDocumentOrderAndNumbersKeepTheirKind() {
    var object = Json.object(Json.parse("{\"b\": 1, \"a\": [2.5, true, null, \"x\\n\\u0041\"]}"));

    assertEquals(List.of("b", "a"), List.copyOf(object.keySet()));
    assertEquals(1L, object.get("b"));
    assertEquals(
        Arrays.asList(new BigDecimal("2.5"), true, null, "x\nA"), Json.array(object.get("a")));
  }

  @Test
  void aRepeatedKeyIsRefused() {
    assertThrows(IllegalArgumentException.class, () -> Json.parse("{\"a\": 1, \"a\": 2}"));
  }

  @Test
  void aRepeatedKeyIsRefusedWhenItsFirstValueIsNull() {
    assertThrows(IllegalArgumentException.class, () -> Json.parse("{\"a\": null, \"a\": null}"));
    assertThrows(IllegalArgumentException.class, () -> Json.parse("{\"a\": null, \"a\": 2}"));
    assertThrows(
        IllegalArgumentException.class, () -> Json.parse("{\"outer\": {\"a\": null, \"a\": 2}}"));
  }

  @Test
  void anObjectMayContainANullMember() {
    var object = Json.object(Json.parse("{\"a\": null}"));

    assertEquals(1, object.size());
    assertEquals(null, object.get("a"));
  }

  @Test
  void textAfterTheValueIsRefused() {
    assertThrows(IllegalArgumentException.class, () -> Json.parse("1 2"));
  }

  @Test
  void aTruncatedEscapeIsRefusedWithTheParsersOwnError() {
    assertThrows(IllegalArgumentException.class, () -> Json.parse("\"a\\"));
    assertThrows(IllegalArgumentException.class, () -> Json.parse("\"\\u00"));
  }

  @ParameterizedTest
  @MethodSource("malformedJson")
  void malformedNumbersStringsAndEscapesAreRefused(String input) {
    assertThrows(IllegalArgumentException.class, () -> Json.parse(input));
  }

  static Stream<String> malformedJson() {
    var slash = "\\";
    var invalidUnicodeDigit = "\"" + slash + "u" + '\u0661' + "234\"";
    var rawControls =
        java.util.stream.IntStream.range(0, 0x20).mapToObj(control -> "\"" + (char) control + "\"");
    return Stream.concat(
        Stream.of(
            "01",
            "-01",
            "+1",
            "-",
            "1.",
            ".1",
            "1e",
            "1e+",
            "--1",
            "\"" + slash + "u12G4\"",
            "\"" + slash + "u+000\"",
            "\"" + slash + "u-000\"",
            invalidUnicodeDigit),
        rawControls);
  }

  @Test
  void escapedControlsAreAccepted() {
    var controls = new String(new char[] {'\b', '\f', '\n', '\r', '\t', 0, 0x1f});

    assertEquals(controls, Json.parse("\"\\b\\f\\n\\r\\t\\u0000\\u001f\""));
  }

  @Test
  void nestingIsLimitedTo128ContainersAndIgnoresBracesInStrings() {
    Object value = Json.parse(nestedArrays(128));
    for (int depth = 0; depth < 128; depth++) {
      value = Json.array(value).getFirst();
    }
    assertEquals(0L, value);
    assertThrows(IllegalArgumentException.class, () -> Json.parse(nestedArrays(129)));
    var braces = "{".repeat(129);
    assertEquals(braces, Json.parse("\"" + braces + "\""));
  }

  private static String nestedArrays(int depth) {
    return "[".repeat(depth) + "0" + "]".repeat(depth);
  }
}
