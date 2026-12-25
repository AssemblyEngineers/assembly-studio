package org.assemblyengine.studio.api;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

/// The form a survey request has to take before anything is asked of the engine.
class SurveyRequestTest {
  private static Jobs.SurveyRequest request(String job, Map<String, String> settings, String path) {
    return new Jobs.SurveyRequest(job, Jobs.SurveyArea.SELECTION, settings, path);
  }

  // Plants: a path the engine would refuse or that leaves the design passes, or a setting without a
  // name or a value does.
  @Test
  void aRequestNamesASurveyItsSettingsAndADesignFileForNewElements() {
    assertDoesNotThrow(() -> request("copy_style", Map.of("name", "stone"), "styles/new.ae"));
    var paths =
        List.of(
            "",
            "site.ae",
            "new.txt",
            "/new.ae",
            "a//new.ae",
            "./new.ae",
            "../new.ae",
            ".ae/new.ae",
            "a\\new.ae",
            "c:/new.ae",
            "new\n.ae",
            "data/new.ae",
            "DATA/new.ae");
    for (var path : paths)
      assertThrows(IllegalArgumentException.class, () -> request("s", Map.of(), path), path);
    for (var job : List.of("", "Copy", "copy-style", "1st"))
      assertThrows(IllegalArgumentException.class, () -> request(job, Map.of(), "new.ae"), job);
    for (var settings : List.of(Map.of("Name", "stone"), Map.of("name", "")))
      assertThrows(IllegalArgumentException.class, () -> request("s", settings, "new.ae"));

    var many = new HashMap<String, String>();
    for (int i = 0; i < 32; i++) many.put("s" + i, "1");
    assertDoesNotThrow(() -> request("s", many, "new.ae"));
    many.put("one_more", "1");
    assertThrows(IllegalArgumentException.class, () -> request("s", many, "new.ae"));
  }

  // Plant: half a surrogate pair reaches the engine, which never answers it.
  @Test
  void textThatIsNotValidUnicodeIsRefusedInEveryString() {
    var whole = "\ud83e\uddf1";
    assertDoesNotThrow(() -> request("s", Map.of("name", whole), whole + ".ae"));
    assertDoesNotThrow(() -> new Jobs.Request("s", Map.of("element", whole)));
    for (var half : List.of("x\ud800", "\udc00x", "\udc00\ud800")) {
      var refused =
          List.<Executable>of(
              () -> request("s", Map.of(), half + ".ae"),
              () -> request("s", Map.of("name", half), "new.ae"),
              () -> new Jobs.Request(half, Map.of()),
              () -> new Jobs.Request("s", Map.of(half, "a")),
              () -> new Jobs.Request("s", Map.of("element", half)),
              () -> Jobs.Request.forElement("s", half));
      for (var request : refused) assertThrows(IllegalArgumentException.class, request);
    }
  }
}
