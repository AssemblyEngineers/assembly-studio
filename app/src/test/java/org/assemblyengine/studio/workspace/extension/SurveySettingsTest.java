package org.assemblyengine.studio.workspace.extension;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.studio.serve.JobClient.Setting;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class SurveySettingsTest {
  private static final List<Setting> DECLARED =
      List.of(
          new Setting("width", "INTEGER", true, List.of(), "Ridge width", 1L, 9L),
          new Setting("depth", "INTEGER", false, List.of(), "depth", 0L, null),
          new Setting("grade", "NUMBER", false, List.of(), "Grade", "1/4", 2L),
          new Setting("edge", "CHOICE", false, List.of("open", "closed"), "Edge", null, null),
          new Setting("surface", "RESOURCE_ID", false, List.of(), "Surface", null, null),
          new Setting("style", "NAME", false, List.of(), "Style", null, null),
          new Setting("rise", "NUMBER", false, List.of(), "Rise", null, "3/2"));

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "height | 3 | Ridge has no setting called height.",
        "width | three | Ridge width must be a whole number.",
        "width | 03 | Ridge width must be a whole number.",
        "width | 0 | Ridge width must be from 1 to 9.",
        "width | 10 | Ridge width must be from 1 to 9.",
        "depth | -1 | depth must be at least 0.",
        "depth | 9223372036854775808 | depth must be a whole number.",
        "rise | 9223372036854775808 | Rise must be a whole number or a fraction in lowest terms, such as 3/2.",
        "rise | 1/9223372036854775808 | Rise must be a whole number or a fraction in lowest terms, such as 3/2.",
        "grade | 0.5 | Grade must be a whole number or a fraction in lowest terms, such as 3/2.",
        "grade | 2/4 | Grade must be a whole number or a fraction in lowest terms, such as 3/2.",
        "grade | 2/1 | Grade must be a whole number or a fraction in lowest terms, such as 3/2.",
        "grade | 1/8 | Grade must be from 1/4 to 2.",
        "grade | 9/4 | Grade must be from 1/4 to 2.",
        "rise | 8/5 | Rise must be at most 3/2.",
        "edge | ajar | Edge must be one of open, closed.",
        "surface | stone | Surface must be a resource id, such as minecraft:stone.",
        "style | Old | Style must be a name of lowercase letters, digits and underscores that starts with a letter."
      })
  void aValueTheSurveyCannotTakeIsRefusedInWords(String name, String value, String sentence) {
    var given = new java.util.HashMap<>(Map.of("width", "3"));
    given.put(name, value);

    assertEquals(Optional.of(sentence), SurveySettings.refused("Ridge", DECLARED, given));
  }

  @ParameterizedTest
  @CsvSource({
    "width, 1",
    "width, 9",
    "depth, 0",
    "grade, 1/4",
    "grade, 2",
    "rise, -5",
    "edge, closed",
    "surface, minecraft:stone",
    "style, old_2"
  })
  void aValueWithinWhatIsDeclaredPasses(String name, String value) {
    var given = new java.util.HashMap<>(Map.of("width", "3"));
    given.put(name, value);

    assertEquals(Optional.empty(), SurveySettings.refused("Ridge", DECLARED, given));
  }

  // Plant: a resource id longer than the engine takes passes.
  @Test
  void aResourceIdIsAtMostAsLongAsTheEngineTakes() {
    var longest = "minecraft:" + "a".repeat(246);
    var given = Map.of("width", "3", "surface", longest);
    assertEquals(Optional.empty(), SurveySettings.refused("Ridge", DECLARED, given));
    var longer = Map.of("width", "3", "surface", longest + "a");
    assertEquals(
        Optional.of("Surface must be a resource id, such as minecraft:stone."),
        SurveySettings.refused("Ridge", DECLARED, longer));
  }

  // Plant: the engine names the first wrong setting by name, and Studio another.
  @Test
  void theFirstWrongSettingByNameIsTheOneRefused() {
    assertEquals(
        Optional.of("Ridge needs a value for Ridge width."),
        SurveySettings.refused("Ridge", DECLARED, Map.of("zone", "1")));
    assertEquals(
        Optional.of("Edge must be one of open, closed."),
        SurveySettings.refused("Ridge", DECLARED, Map.of("edge", "ajar", "style", "X")));
  }

  @Test
  void anIntegerIsSentAsANumberAndEverythingElseAsText() {
    assertEquals(
        Map.of("width", 3L, "grade", "1/2", "style", "old"),
        SurveySettings.wire(DECLARED, Map.of("style", "old", "width", "3", "grade", "1/2")));
  }
}
