package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.DefaultKeyboardFocusManager;
import java.awt.KeyboardFocusManager;
import java.awt.event.FocusEvent;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.forms.MemberPresentation;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.inspector.ElementInspector;
import org.assemblyengine.studio.workspace.inspector.InspectorTestHooks;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class InspectorSingleRenderLiveTest {
  private static final String SLOPE = "field-cut_slope";
  private static final String PAD_LEVEL = "field-pads-0-level";
  private static final ShapeId PAD = new ShapeId("pads", 0, "box");
  @TempDir Path temporary;

  @Test
  void aRefreshPreservesAFocusedDraftUntilItsWrittenValueChanges() throws Exception {
    var fixture = EarthworksWorkspaceFixture.copy(temporary);
    var model = DemoSite.openLocal(fixture.site());
    var priorManager = KeyboardFocusManager.getCurrentKeyboardFocusManager();
    var focus = new WindowFocus();
    SwingUtilities.invokeAndWait(() -> KeyboardFocusManager.setCurrentKeyboardFocusManager(focus));
    try {
      var view = fixture.open(Theme.DARK, model);
      try {
        load(view, (LanguageServerSession) model.lsp(), fixture, focus);
        var inspector = view.elementInspector();
        var builds = new AtomicInteger();
        var slope = observeBuilds(inspector, builds);
        assertEquals(1, builds.get());

        SwingUtilities.invokeAndWait(() -> focus.grant(slope));
        SwingUtilities.invokeAndWait(() -> typeDraft(view, slope));
        refresh(inspector);
        assertSame(slope, onEdt(() -> named(inspector, SLOPE)));
        assertEquals(1, builds.get());

        SwingUtilities.invokeAndWait(() -> {
          assertDraftSelection(slope);
          changePadLevel(view);
        });
        awaitState(
            () ->
                named(inspector, PAD_LEVEL) instanceof JTextField level
                    && "-59".equals(level.getText())
                    && named(inspector, SLOPE) != slope
                    && focus.getFocusOwner() == named(inspector, SLOPE),
            "the refreshed Inspector and its keyboard focus",
            60);
        SwingUtilities.invokeAndWait(() -> assertRestored(view, focus));
        assertEquals(2, builds.get(), "One settings tree per binding");
        writeSlopeInEditor(view, focus);
        assertEquals(3, builds.get(), "One settings tree for the newly written slope");
      } finally {
        SwingUtilities.invokeAndWait(view::dispose);
      }
    } finally {
      SwingUtilities.invokeAndWait(
          () -> KeyboardFocusManager.setCurrentKeyboardFocusManager(priorManager));
    }
  }

  private static void load(
      WorkspaceView view,
      LanguageServerSession engine,
      EarthworksWorkspaceFixture fixture,
      WindowFocus focus)
      throws Exception {
    onEdt(view::extensionSession).ready().get(15, TimeUnit.SECONDS);
    WorkspaceTestSupport.awaitLoaded(view);
    fixture.selectStoredInputs(engine);
    EarthworksWorkspaceFixture.awaitGrade(engine, 60);
    SwingUtilities.invokeAndWait(() -> {
      InspectorTestHooks.focusRequest(view.elementInspector(), focus::grant);
      view.reveal("grade");
    });
    awaitState(() -> named(view.elementInspector(), SLOPE) != null, "the live slope setting", 60);
  }

  private static JTextField observeBuilds(ElementInspector inspector, AtomicInteger builds)
      throws Exception {
    var initial =
        onEdt(() -> {
          var field = named(inspector, SLOPE);
          var presentation = MemberPresentation.from(inspector.currentMembers().members());
          InspectorTestHooks.presentationProvider(
              inspector,
              new MemberPresentation.Provider() {
                @Override
                public MemberPresentation member(Member member) {
                  return presentation.member(member);
                }

                @Override
                public List<MemberPresentation.Group> groups() {
                  builds.incrementAndGet();
                  return presentation.groups();
                }
              });
          inspector.refresh();
          return field;
        });
    awaitState(
        () -> named(inspector, SLOPE) instanceof JTextField field && field != initial,
        "the Inspector with the observed presentation",
        60);
    return onEdt(() -> assertInstanceOf(JTextField.class, named(inspector, SLOPE)));
  }

  private static void refresh(ElementInspector inspector) throws Exception {
    var prior = onEdt(inspector::currentMembers);
    SwingUtilities.invokeAndWait(inspector::refresh);
    awaitState(
        () -> inspector.currentMembers() != null && inspector.currentMembers() != prior,
        "the refreshed member reply",
        60);
  }

  private static void typeDraft(WorkspaceView view, JTextField slope) {
    slope.selectAll();
    slope.replaceSelection("3/8");
    slope.setCaretPosition(3);
    slope.moveCaretPosition(1);
    view.shapesForTest().selectInCanvas(PAD);
    assertEquals(PAD, view.elementInspector().currentAddress());
  }

  private static void changePadLevel(WorkspaceView view) {
    var source = ExtensionUiFixture.currentEditor(view.editorPanel());
    var previous = "level = -60";
    int start = source.getText().indexOf(previous);
    assertTrue(start >= 0);
    source.replaceRange("level = -59", start, start + previous.length());
  }

  private static void assertRestored(WorkspaceView view, WindowFocus focus) {
    var inspector = view.elementInspector();
    var field = assertInstanceOf(JTextField.class, focus.getFocusOwner());
    assertSame(named(inspector, SLOPE), field);
    assertDraftSelection(field);
    assertEquals(PAD, inspector.currentAddress());
    assertNotNull(named(inspector, "source-cut_slope--1-null"));
    assertFalse(view.editorPanel().currentText().contains("3/8"));
  }

  private static void writeSlopeInEditor(WorkspaceView view, WindowFocus focus) throws Exception {
    var previous = onEdt(focus::getFocusOwner);
    SwingUtilities.invokeAndWait(() -> {
      var source = ExtensionUiFixture.currentEditor(view.editorPanel());
      var line = "fits = [berm]";
      int start = source.getText().indexOf(line);
      assertTrue(start >= 0);
      int end = start + line.length();
      source.insert("\n  cut_slope = 1/2", end);
    });
    var inspector = view.elementInspector();
    awaitState(
        () ->
            named(inspector, SLOPE) instanceof JTextField field
                && field != previous
                && focus.getFocusOwner() == field
                && "1/2".equals(field.getText()),
        "the newly written slope in the focused Inspector field",
        60);
    assertEquals(PAD, onEdt(inspector::currentAddress));
  }

  private static void assertDraftSelection(JTextField field) {
    assertEquals("3/8", field.getText());
    assertEquals(3, field.getCaret().getMark());
    assertEquals(1, field.getCaret().getDot());
  }

  /// Delivers focus events without requiring a native window to become active.
  private static final class WindowFocus extends DefaultKeyboardFocusManager {
    private Component owner;

    @Override
    public Component getFocusOwner() {
      return owner;
    }

    @Override
    public Component getPermanentFocusOwner() {
      return owner;
    }

    void grant(Component next) {
      var previous = owner;
      if (previous == next) return;
      owner = next;
      if (previous != null)
        for (var listener : previous.getFocusListeners())
          listener.focusLost(new FocusEvent(previous, FocusEvent.FOCUS_LOST, false, next));
      for (var listener : next.getFocusListeners())
        listener.focusGained(new FocusEvent(next, FocusEvent.FOCUS_GAINED, false, previous));
    }
  }
}
