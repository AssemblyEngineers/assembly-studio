package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.junit.jupiter.api.Test;

class DisplayedFrameTest {
  private static final Camera CAMERA = new Camera(0, 0, 0, 0, 0.5, 100);
  private static final List<LanguageServer.Box> ELEMENT =
      List.of(new LanguageServer.Box(0, 0, 0, 199, 4, 4));

  /// A frame answers clicks only while the screen dims what the next one would, whether by the
  /// sphere or by an element's cells.
  @Test
  void aFrameDrawnWithSeeThroughAnswersInputOnlyWhileItIsOn() throws Exception {
    for (var drawn : List.of(params(24, List.of()), params(0, ELEMENT))) {
      var displayed = shown(drawn);
      assertTrue(answers(displayed, drawn.seeThrough(), drawn.element()));
      assertFalse(answers(displayed, 0, List.of()));
    }
    var whole = shown(params(0, List.of()));
    assertTrue(answers(whole, 0, List.of()));
    assertFalse(answers(whole, 24, List.of()));
    assertFalse(answers(whole, 0, ELEMENT));
  }

  /// The choice can change while the frame stays on screen, as while the design is checked, and
  /// picking would then look past other ground than the frame dims.
  @Test
  void aFrameThatDimsOtherGroundThanTheNextOneAnswersNoInput() throws Exception {
    var other = List.of(new LanguageServer.Box(0, 0, 9, 199, 4, 13));
    var nearby = shown(params(24, List.of()));
    assertFalse(answers(nearby, 0, ELEMENT), "the sphere drawn, an element chosen");
    assertFalse(answers(nearby, 12, List.of()), "another radius");
    var element = shown(params(0, ELEMENT));
    assertFalse(answers(element, 24, List.of()), "an element drawn, the sphere chosen");
    assertFalse(answers(element, 0, other), "one element drawn, another chosen");
    assertTrue(answers(element, 0, List.copyOf(ELEMENT)), "the same cells read again");
  }

  private static boolean answers(
      DisplayedFrame displayed, float seeThrough, List<LanguageServer.Box> element) {
    return displayed.answersInput(CAMERA, seeThrough, element, 640, 480, 1, null);
  }

  private static RenderThread.Params params(float radius, List<LanguageServer.Box> element) {
    return new RenderThread.Params(
        CAMERA,
        null,
        640,
        480,
        1,
        0,
        0,
        0,
        radius,
        List.of(),
        0,
        0,
        false,
        ComparisonLook.AFTER,
        element);
  }

  // Only the render thread fills a frame, so this stands in for it.
  private static DisplayedFrame shown(RenderThread.Params params) throws Exception {
    var frame = new RenderThread.Frame();
    var field = RenderThread.Frame.class.getDeclaredField("params");
    field.setAccessible(true);
    field.set(frame, params);
    var displayed = new DisplayedFrame();
    displayed.show(frame);
    return displayed;
  }
}
