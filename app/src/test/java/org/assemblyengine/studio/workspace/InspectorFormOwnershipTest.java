package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServer.Element;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.schematic.SchematicView;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class InspectorFormOwnershipTest {
  private static final String PATH = "site.ae";
  private static final String SNAPSHOT = "a".repeat(64);
  private static final ShapeId AREA = new ShapeId("area", -1, null);

  @Test
  void aNewDeclarationStartRetiresAnUnchangedLookingForm(@TempDir Path site) throws Exception {
    var fixture = open(site);
    try {
      var original = ExtensionUiFixture.edt(fixture::field);
      SwingUtilities.invokeAndWait(() -> {
        original.setText("3");
        fixture.elements = List.of(element("deck", 1), element("ramp", 2));
        fixture.inspector.refresh();
      });
      SwingUtilities.invokeAndWait(() -> {
        var replacement = fixture.field();
        assertNotSame(original, replacement);
        assertEquals("1", replacement.getText());
        original.postActionEvent();
        assertEquals(0, fixture.prints.size());
        fixture.submit("4");
        assertEquals(
            Map.of("path", PATH, "start", position(1)), fixture.prints.getFirst().get("target"));
      });
    } finally {
      fixture.close();
    }
  }

  @Test
  void aPrintForTheOldDeclarationCannotWriteOrOfferRecovery(@TempDir Path site) throws Exception {
    var fixture = open(site);
    try {
      SwingUtilities.invokeAndWait(() -> {
        fixture.submit("3");
        fixture.elements = List.of(element("deck", 1), element("ramp", 2));
        fixture.inspector.refresh();
      });
      SwingUtilities.invokeAndWait(() -> assertEquals("1", fixture.field().getText()));
      fixture.print.complete(fixture.printReply());
      SwingUtilities.invokeAndWait(() -> {
        assertNull(fixture.write);
        assertNotNull(fixture.inspector.recoveryUnavailable("inspector.recover-setting"));
        assertEquals("1", fixture.field().getText());
      });
    } finally {
      fixture.close();
    }
  }

  @Test
  void anAcceptedWriteIsReportedForItsOriginalElementAfterSelectionMoves(@TempDir Path site)
      throws Exception {
    var fixture = open(site);
    try {
      SwingUtilities.invokeAndWait(() -> fixture.submit("3"));
      fixture.print.complete(fixture.printReply());
      SwingUtilities.invokeAndWait(() -> {
        assertNotNull(fixture.write);
        fixture.selection.select("ramp");
      });
      SwingUtilities.invokeAndWait(() -> {
        var ramp = fixture.field();
        fixture.finishWrite();
        assertEquals(List.of("deck"), fixture.writtenElements);
        assertSame(ramp, fixture.field());
        assertEquals("1", ramp.getText());
        assertNull(fixture.inspector.recoveryDetails());
      });
      assertEquals("3\n", Files.readString(site.resolve(PATH)));
    } finally {
      fixture.close();
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void aDrawingCompletionRevealsItsShapeOnlyInTheOriginalSelection(
      boolean selectAnotherElement, @TempDir Path site) throws Exception {
    var fixture = open(site);
    try {
      var next = new MemberValue.BoxValue(new Span(new Point(0, 0, 0), new Point(4, 4, 4)));
      SwingUtilities.invokeAndWait(() ->
          fixture.inspector.commit(
              AREA,
              next,
              "Add",
              () -> true,
              reason -> {
                assertNull(reason);
                fixture.inspector.revealShape(AREA);
              }));
      fixture.print.complete(fixture.printReply("0 0 0 4 4 4"));
      SwingUtilities.invokeAndWait(() -> {
        assertNotNull(fixture.write);
        if (selectAnotherElement) fixture.selection.select("ramp");
      });
      SwingUtilities.invokeAndWait(() -> {
        assertNull(fixture.inspector.currentAddress());
        fixture.finishWrite();
        assertEquals(List.of("deck"), fixture.writtenElements);
        assertEquals(selectAnotherElement ? null : AREA, fixture.inspector.currentAddress());
      });
    } finally {
      fixture.close();
    }
  }

  @Test
  void anOlderMemberReplyCannotReplaceTheFormForTheCurrentSelection(@TempDir Path site)
      throws Exception {
    var fixture = open(site);
    try {
      var delayed = new CompletableFuture<Object>();
      SwingUtilities.invokeAndWait(() -> {
        fixture.nextRead = delayed;
        fixture.inspector.refresh();
        fixture.selection.select("ramp", Path.of(PATH));
      });
      var ramp = ExtensionUiFixture.edt(fixture::field);
      delayed.complete(memberReply("deck", SNAPSHOT, 1, 7));
      SwingUtilities.invokeAndWait(() -> {
        assertSame(ramp, fixture.field());
        assertEquals("1", ramp.getText());
        assertEquals("ramp", fixture.inspector.currentMembers().members().element().name());
      });
    } finally {
      fixture.close();
    }
  }

  @Test
  void anUnusableReplyWithdrawsTheFormAndOffersRetry(@TempDir Path site) throws Exception {
    var fixture = open(site);
    try {
      var invalid = new LinkedHashMap<>(memberReply("deck", SNAPSHOT, 1, 1));
      invalid.put("element", Map.of("name", "deck", "kind", "landform", "component", "example"));
      SwingUtilities.invokeAndWait(() -> {
        fixture.inspector.commit(
            AREA,
            new MemberValue.BoxValue(new Span(new Point(0, 0, 0), new Point(4, 4, 4))),
            "Move",
            () -> true,
            reason -> {});
        fixture.nextRead = CompletableFuture.completedFuture(invalid);
        fixture.inspector.refresh();
      });
      SwingUtilities.invokeAndWait(() -> {
        assertNull(fixture.inspector.currentMembers());
        assertNull(fixture.inspector.formMembers());
        assertNull(ExtensionUiFixture.named(fixture.inspector, "field-rise"));
        assertNull(fixture.inspector.recoveryUnavailable("inspector.retry-settings"));
        fixture.inspector.runRecovery("inspector.retry-settings");
      });
      SwingUtilities.invokeAndWait(() -> assertEquals("1", fixture.field().getText()));
      fixture.print.complete(fixture.printReply());
      SwingUtilities.invokeAndWait(() -> assertNull(fixture.write));
    } finally {
      fixture.close();
    }
  }

  @Test
  void aReplyRequestedDuringTheWriteCannotRestoreTheInputPublication(@TempDir Path site)
      throws Exception {
    var fixture = open(site);
    try {
      var field = ExtensionUiFixture.edt(fixture::field);
      SwingUtilities.invokeAndWait(() -> fixture.submit("3"));
      fixture.print.complete(fixture.printReply());
      var delayed = new CompletableFuture<Object>();
      SwingUtilities.invokeAndWait(() -> {
        fixture.nextRead = delayed;
        fixture.inspector.refresh();
        fixture.finishWrite();
      });
      delayed.complete(memberReply("deck", SNAPSHOT, 1, 1));
      SwingUtilities.invokeAndWait(() -> {
        assertSame(field, fixture.field());
        assertEquals("3", field.getText());
        fixture.snapshot = "b".repeat(64);
        fixture.compile = 2;
        fixture.rise = 3;
        fixture.inspector.refresh();
      });
      SwingUtilities.invokeAndWait(() -> {
        assertSame(field, fixture.field());
        assertEquals(
            fixture.snapshot, fixture.inspector.formMembers().members().retained().snapshot());
        fixture.rise = 1;
        fixture.compile = 3;
        fixture.snapshot = SNAPSHOT;
        fixture.inspector.refresh();
      });
      SwingUtilities.invokeAndWait(() -> assertEquals("1", fixture.field().getText()));
    } finally {
      fixture.close();
    }
  }

  private static Fixture open(Path site) throws Exception {
    Files.writeString(site.resolve(PATH), "1\n");
    return ExtensionUiFixture.edt(() -> new Fixture(site));
  }

  private static Element element(String name, int character) {
    return new Element(name, "platform", "example", PATH, 0, 1, null, character, 0);
  }

  private static Map<String, Object> position(int character) {
    return Map.of("line", 0L, "character", (long) character);
  }

  private static Map<String, Object> memberReply(
      String name, String snapshot, long compile, long rise) {
    var box = new Span(new Point(0, 0, 0), new Point(2, 2, 2));
    return Map.of(
        "compile",
        compile,
        "snapshot",
        snapshot,
        "versions",
        Map.of(),
        "stale",
        false,
        "element",
        Map.of("name", name, "kind", "platform", "component", "example"),
        "members",
        List.of(member("rise", "INTEGER", rise), member("area", "BOX", box.toJson())));
  }

  private static Map<String, Object> member(String name, String type, Object value) {
    var member = new LinkedHashMap<String, Object>();
    member.put("name", name);
    member.put("type", type);
    member.put("presence", "required");
    member.put("words", null);
    member.put("fields", null);
    member.put("value", value);
    member.put("range", Map.of("start", position(0), "end", position(1)));
    return member;
  }

  private static final class Fixture implements ServeChannel {
    final Path site;
    final ElementSelection selection = new ElementSelection();
    final List<Map<String, Object>> prints = new ArrayList<>();
    final List<String> writtenElements = new ArrayList<>();
    final CompletableFuture<Object> print = new CompletableFuture<>();
    final ElementInspector inspector;
    List<Element> elements = List.of(element("deck", 0), element("ramp", 2));
    String snapshot = SNAPSHOT;
    long compile = 1;
    long rise = 1;
    CompletableFuture<Object> nextRead;
    WorkspaceEdit edit;
    Consumer<WorkspaceEditApplier.Outcome> write;

    Fixture(Path site) {
      this.site = site;
      StudioTheme.install(Theme.DARK);
      inspector =
          new ElementInspector(
              server(),
              new SchematicView(),
              selection,
              new WorkspaceClient(this),
              (edit, done) -> {
                this.edit = edit;
                write = done;
              },
              id -> {},
              false);
      inspector.onMemberWritten(change -> writtenElements.add(change.element()));
      var shapes = new ElementShapes();
      inspector.onMembers(selected -> {
        if (selected == null) shapes.rebuild(List.of(), ElementShapes::fallbackName);
        else shapes.rebuild(selected.members());
      });
      inspector.configureShapes(shapes, null);
      selection.select("deck");
    }

    private LanguageServer server() {
      var fallback = new UnavailableLanguageServer();
      return (LanguageServer)
          Proxy.newProxyInstance(
              getClass().getClassLoader(),
              new Class<?>[] {LanguageServer.class},
              (proxy, method, args) ->
                  switch (method.getName()) {
                    case "state" -> LanguageServer.State.READY;
                    case "elements" -> elements;
                    case "elementsSnapshot" -> Optional.of(snapshot);
                    default -> method.invoke(fallback, args);
                  });
    }

    JTextField field() {
      return assertInstanceOf(JTextField.class, ExtensionUiFixture.named(inspector, "field-rise"));
    }

    void submit(String text) {
      var field = field();
      field.setText(text);
      field.postActionEvent();
      assertEquals(text, field.getText());
    }

    void finishWrite() {
      assertNotNull(write);
      var result = new WorkspaceEditApplier(site, file -> Optional.empty()).apply(edit);
      write.accept(assertInstanceOf(WorkspaceEditApplier.Applied.class, result));
    }

    void close() throws Exception {
      SwingUtilities.invokeAndWait(inspector::dispose);
    }

    @Override
    public CompletableFuture<Object> request(String method, Map<String, Object> params) {
      return switch (method) {
        case "ae/workspace/members" -> readMembers(params);
        case "ae/workspace/print" -> {
          prints.add(params);
          yield print;
        }
        default -> throw new AssertionError(method);
      };
    }

    private CompletableFuture<Object> readMembers(Map<String, Object> params) {
      if (nextRead != null) {
        var delayed = nextRead;
        nextRead = null;
        return delayed;
      }
      var name =
          elements.stream()
              .filter(candidate -> position(candidate.firstCharacter()).equals(params.get("start")))
              .findFirst()
              .orElseThrow()
              .name();
      return CompletableFuture.completedFuture(memberReply(name, snapshot, compile, rise));
    }

    Map<String, Object> printReply() {
      return printReply("3");
    }

    Map<String, Object> printReply(String text) {
      var document = new LinkedHashMap<String, Object>();
      document.put("uri", site.resolve(PATH).toUri().toString());
      document.put("version", null);
      return Map.of(
          "compile",
          1L,
          "snapshot",
          SNAPSHOT,
          "versions",
          Map.of(),
          "stale",
          false,
          "text",
          text,
          "edit",
          Map.of(
              "documentChanges",
              List.of(
                  Map.of(
                      "textDocument",
                      document,
                      "edits",
                      List.of(
                          Map.of(
                              "range",
                              Map.of("start", position(0), "end", position(1)),
                              "newText",
                              text))))));
    }

    @Override
    public boolean notify(String method, Map<String, Object> params, Object key) {
      return false;
    }

    @Override
    public Runnable subscribe(String method, Consumer<Map<String, Object>> listener) {
      return () -> {};
    }
  }
}
