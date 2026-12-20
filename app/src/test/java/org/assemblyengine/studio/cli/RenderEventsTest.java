package org.assemblyengine.studio.cli;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.nio.charset.StandardCharsets;
import org.assemblyengine.studio.artifacts.RenderInspection.Camera;
import org.assemblyengine.studio.artifacts.RenderInspection.Position;
import org.junit.jupiter.api.Test;

class RenderEventsTest {
  private String fixture(String name) throws Exception {
    try (var input = getClass().getResourceAsStream("/cli/render/" + name + ".jsonl")) {
      assertNotNull(input);
      return new String(input.readAllBytes(), StandardCharsets.UTF_8);
    }
  }

  @Test
  void acceptsPinnedConformanceOutcomes() throws Exception {
    assertInstanceOf(
        RenderEvents.Rendered.class,
        RenderEvents.parse(fixture("rendered"), 0, "p-5160af9d302b9546", "iso", "change"));
    assertInstanceOf(
        RenderEvents.Unavailable.class,
        RenderEvents.parse(fixture("unavailable"), 0, "p-5a5850a1858414f8", "top", "change"));
  }

  @Test
  void movedCameraFinishesAtItsOwnSlot() throws Exception {
    String plan = "p-5160af9d302b9546";
    var camera = new Camera(90, 15, 60, new Position(1, 0, -2));
    String stream = fixture("rendered");
    String moved = stream.replace("iso.change.png", "iso.change.camera.png");
    assertInstanceOf(
        RenderEvents.Rendered.class, RenderEvents.parse(moved, 0, plan, "iso", "change", camera));
    assertInstanceOf(
        RenderEvents.Invalid.class, RenderEvents.parse(stream, 0, plan, "iso", "change", camera));
    assertInstanceOf(
        RenderEvents.Invalid.class,
        RenderEvents.parse(moved, 0, plan, "iso", "change", Camera.DEFAULT));
    assertInstanceOf(
        RenderEvents.Rendered.class,
        RenderEvents.parse(stream, 0, plan, "iso", "change", Camera.DEFAULT));
  }

  @Test
  void rejectsMismatchesAndIncompleteStreams() throws Exception {
    String stream = fixture("rendered");
    for (String bad :
        new String[] {
          stream.trim(),
          stream + "{}\n",
          stream.replace("iso.change.png", "top.change.png"),
          stream.replace("\"findings\":[]", "\"findings\":[{}]"),
          stream.replace("\"path\":", "\"extra\":0,\"path\":")
        })
      assertInstanceOf(
          RenderEvents.Invalid.class,
          RenderEvents.parse(bad, 0, "p-5160af9d302b9546", "iso", "change"));
    assertInstanceOf(
        RenderEvents.Invalid.class,
        RenderEvents.parse(stream, 1, "p-5160af9d302b9546", "iso", "change"));
    assertInstanceOf(
        RenderEvents.Invalid.class,
        RenderEvents.parse(stream, 0, "p-5160af9d302b9546", "top", "change"));
    assertInstanceOf(
        RenderEvents.Invalid.class,
        RenderEvents.parse(stream, 0, "p-5160af9d302b9547", "iso", "change"));
    assertInstanceOf(
        RenderEvents.Invalid.class,
        RenderEvents.parse(
            stream.replace(",\"path\":\".ae/plans/p-5160af9d302b9546/renders/iso.change.png\"", ""),
            0,
            "p-5160af9d302b9546",
            "iso",
            "change"));
  }

  @Test
  void validatesRefusalAndFaultExitClasses() {
    String start =
        "{\"event\":\"started\",\"command\":\"render\",\"plan_id\":\"p-5160af9d302b9546\",\"view\":\"iso\",\"image\":\"change\"}\n";
    String refusal = start + "{\"event\":\"refused\",\"findings\":[]}\n";
    assertInstanceOf(
        RenderEvents.Refused.class,
        RenderEvents.parse(refusal, 1, "p-5160af9d302b9546", "iso", "change"));
    assertInstanceOf(
        RenderEvents.Invalid.class,
        RenderEvents.parse(refusal, 0, "p-5160af9d302b9546", "iso", "change"));
    String fault =
        start
            + "{\"event\":\"failed\",\"fault\":{\"kind\":\"io\",\"path\":\"x\",\"message\":\"error\"}}\n";
    assertInstanceOf(
        RenderEvents.IoFailure.class,
        RenderEvents.parse(fault, 4, "p-5160af9d302b9546", "iso", "change"));
    assertInstanceOf(
        RenderEvents.Invalid.class,
        RenderEvents.parse(fault, 3, "p-5160af9d302b9546", "iso", "change"));
  }

  @Test
  void rejectsContradictoryResultsAndUnexpectedFields() throws Exception {
    String rendered = fixture("rendered");
    String unavailable = fixture("unavailable");
    String finding = "{\"code\":\"AE7001\",\"cause\":\"no_cells\",\"message\":\"No cells\"}";
    for (String bad :
        new String[] {
          rendered.replace("\"command\":\"render\"", "\"command\":\"plan\""),
          rendered.replace("\"image\":\"change\"", "\"image\":\"before\""),
          rendered.replace("\"view\":\"iso\"", "\"view\":\"top\""),
          rendered.replace("\"command\":", "\"extra\":0,\"command\":"),
          rendered.replace("\"findings\":[]", "\"findings\":[" + finding + "]"),
          unavailable.replace(
              "\"findings\":[",
              "\"path\":\".ae/plans/p-5a5850a1858414f8/renders/top.change.png\",\"findings\":["),
          unavailable.replace("\"findings\":[", "\"findings\":[" + finding + ",")
        }) {
      String plan =
          bad.contains("p-5a5850a1858414f8") ? "p-5a5850a1858414f8" : "p-5160af9d302b9546";
      String view = plan.equals("p-5a5850a1858414f8") ? "top" : "iso";
      assertInstanceOf(
          RenderEvents.Invalid.class, RenderEvents.parse(bad, 0, plan, view, "change"));
    }
  }

  @Test
  void rejectsUnknownFaultsAndIncorrectFaultExit() {
    String start =
        "{\"event\":\"started\",\"command\":\"render\",\"plan_id\":\"p-5160af9d302b9546\",\"view\":\"iso\",\"image\":\"change\"}\n";
    String engine =
        start
            + "{\"event\":\"failed\",\"fault\":{\"kind\":\"engine\",\"invariant\":\"broken\",\"message\":\"error\"}}\n";
    assertInstanceOf(
        RenderEvents.EngineFailure.class,
        RenderEvents.parse(engine, 3, "p-5160af9d302b9546", "iso", "change"));
    assertInstanceOf(
        RenderEvents.Invalid.class,
        RenderEvents.parse(engine, 4, "p-5160af9d302b9546", "iso", "change"));
    assertInstanceOf(
        RenderEvents.Invalid.class,
        RenderEvents.parse(
            engine.replace("\"engine\"", "\"other\""), 3, "p-5160af9d302b9546", "iso", "change"));
    assertInstanceOf(
        RenderEvents.Invalid.class,
        RenderEvents.parse(
            engine.replace("\"invariant\":", "\"extra\":0,\"invariant\":"),
            3,
            "p-5160af9d302b9546",
            "iso",
            "change"));
    assertInstanceOf(
        RenderEvents.Invalid.class,
        RenderEvents.parse(
            start + "{\"event\":\"progress\"}\n", 0, "p-5160af9d302b9546", "iso", "change"));
  }
}
