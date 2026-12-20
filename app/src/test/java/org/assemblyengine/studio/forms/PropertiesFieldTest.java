package org.assemblyengine.studio.forms;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.swing.JTextField;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.junit.jupiter.api.Test;

/// Block state properties as the engine sends them and as a builder types them into the Inspector.
/// The wire value is a JSON object of strings, and the engine writes each value bare.
class PropertiesFieldTest {
  private static MemberValue.PropertiesValue properties(String... pairs) {
    var entries = new LinkedHashMap<String, String>();
    for (int i = 0; i < pairs.length; i += 2) entries.put(pairs[i], pairs[i + 1]);
    return new MemberValue.PropertiesValue(entries);
  }

  // Plant: reading the object as a list or a text value throws or loses the names.
  @Test
  void decodesAJsonObjectOfStrings() {
    var json = Json.parse("{\"facing\":\"north\",\"half\":\"top\",\"age\":\"7\"}");
    assertEquals(
        properties("facing", "north", "half", "top", "age", "7"),
        MemberValue.of(MemberType.PROPERTIES, List.of(), json));
  }

  @Test
  void refusesWireValuesThatAreNotObjectsOfStrings() {
    for (var json : List.of("[\"facing\"]", "\"facing=north\"", "{\"age\":7}", "{\"a\":null}"))
      assertThrows(
          IllegalArgumentException.class,
          () -> MemberValue.of(MemberType.PROPERTIES, List.of(), Json.parse(json)),
          json);
  }

  // Plant: sending the text form or a list of pairs is refused by the engine.
  @Test
  void encodesAsAJsonObjectInTheOrderWritten() {
    assertEquals(
        "{\"half\":\"top\",\"facing\":\"north\"}",
        Json.encode(properties("half", "top", "facing", "north").toJson()));
  }

  @Test
  void roundTripsThroughTheWire() {
    var value = properties("facing", "east", "open", "true", "power", "15");
    assertEquals(
        value,
        MemberValue.of(MemberType.PROPERTIES, List.of(), Json.parse(Json.encode(value.toJson()))));
  }

  // Plant: requiring braces or spaced equals signs refuses what a builder types first.
  @Test
  void readsEntriesWithOrWithoutBracesAndSeparators() {
    var expected = properties("facing", "north", "half", "top");
    assertEquals(expected, ValueControl.properties("facing=north, half=top"));
    assertEquals(expected, ValueControl.properties("facing=north half=top"));
    assertEquals(expected, ValueControl.properties("{ facing = north half = top }"));
    assertEquals(expected, ValueControl.properties("  {facing=north,half=top}  "));
    assertEquals(properties("age", "0"), ValueControl.properties("age=0"));
  }

  // Plant: accepting any text the engine would turn into a quoted value, or a duplicate name.
  @Test
  void refusesWhatTheEngineWouldNotWrite() {
    var tooLong = "a".repeat(65);
    for (var text :
        List.of(
            "",
            "   ",
            "{}",
            "facing",
            "facing=",
            "=north",
            "facing=north=top",
            "facing=north, facing=south",
            "Facing=north",
            "facing=North",
            "facing=-1",
            "facing=01",
            "facing=1.5",
            "facing=\"north\"",
            "{facing=north",
            "facing=north}",
            tooLong + "=north",
            "facing=" + tooLong)) assertNull(ValueControl.properties(text), text);
  }

  // Plant: a 64-digit limit lets through numbers the engine refuses as out of its 64-bit range.
  @Test
  void aWholeNumberValueMustFitASigned64BitInteger() {
    assertEquals(
        properties("age", "9223372036854775807"),
        ValueControl.properties("age=9223372036854775807"));
    assertEquals(properties("age", "1234567890"), ValueControl.properties("age=1234567890"));
    assertNull(ValueControl.properties("age=9223372036854775808"));
    assertNull(ValueControl.properties("age=" + "1".repeat(20)));
    assertNull(ValueControl.properties("age=" + "1".repeat(64)));
  }

  // Plant: refusing blank or empty-brace text leaves a builder no way to clear the setting.
  @Test
  void blankOrEmptyBraceTextClearsTheSetting() throws Exception {
    for (var text : List.of("", "   ", "{}", "{ }", " { } ")) {
      var saved = new ArrayList<MemberValue>();
      var refused = new ArrayList<String>();
      var field = field(properties("facing", "north"), saved, refused);
      field.setText(text);
      field.postActionEvent();
      assertEquals(1, saved.size(), text);
      assertNull(saved.getFirst(), text);
      assertEquals(List.of(), refused, text);
    }
    var refused = new ArrayList<String>();
    var field = field(properties("facing", "north"), new ArrayList<>(), refused);
    field.setText("{ facing");
    field.postActionEvent();
    assertEquals(1, refused.size());
  }

  @Test
  void showsEntriesAsTheFieldReadsThem() {
    var value = properties("facing", "north", "half", "top");
    assertEquals("facing=north, half=top", value.text());
    assertEquals(value, ValueControl.properties(value.text()));
    assertEquals("facing=north, half=top", ValueControl.text(value));
    assertEquals("", ValueControl.text(null));
  }

  @Test
  void theEntriesAreACopy() {
    var source = new LinkedHashMap<String, String>(Map.of("facing", "north"));
    var value = new MemberValue.PropertiesValue(source);
    source.put("half", "top");
    assertEquals(Map.of("facing", "north"), value.entries());
    assertThrows(UnsupportedOperationException.class, () -> value.entries().put("a", "b"));
  }

  // Plant: sending the empty field as an empty record, which the engine refuses, or treating bad
  // text as a save.
  @Test
  void theFieldSetsChangesAndClearsAndRefusesBadText() throws Exception {
    var saved = new ArrayList<MemberValue>();
    var refused = new ArrayList<String>();
    var field = field(null, saved, refused);

    field.setText("facing=north");
    field.postActionEvent();
    assertEquals(List.of(properties("facing", "north")), saved);

    field.setText("facing=north, half=top");
    field.postActionEvent();
    assertEquals(properties("facing", "north", "half", "top"), saved.getLast());

    field.setText("facing=North");
    field.postActionEvent();
    assertEquals(2, saved.size());
    assertEquals(1, refused.size());

    // An optional member is cleared by emptying its field, which removes it from the design.
    field.setText("");
    field.postActionEvent();
    assertEquals(3, saved.size());
    assertNull(saved.getLast());
  }

  @Test
  void theFieldShowsTheWrittenValue() throws Exception {
    var field = field(properties("facing", "north"), new ArrayList<>(), new ArrayList<>());
    assertEquals("facing=north", field.getText());
  }

  private static JTextField field(
      MemberValue written, List<MemberValue> saved, List<String> refused) throws Exception {
    var holder = new JTextField[1];
    javax.swing.SwingUtilities.invokeAndWait(() -> {
      var control =
          ValueControl.create(
              "properties",
              MemberPresentation.fallback("properties"),
              MemberType.PROPERTIES,
              written,
              true,
              ValueControl.Mode.EDIT,
              false,
              (source, next) -> saved.add(next),
              refused::add);
      holder[0] = (JTextField) control;
    });
    return holder[0];
  }
}
