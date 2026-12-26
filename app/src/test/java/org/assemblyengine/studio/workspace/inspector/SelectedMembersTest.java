package org.assemblyengine.studio.workspace.inspector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.api.Workspace.SolveState;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServer.Element;
import org.assemblyengine.studio.schematic.SchematicView;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.site.ElementSelection;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/// The data file that an extension reads for the selected element's member, the solve states of
/// that element, and the requests they cost. The Inspector here is in no window, as a hidden one is
/// not on screen.
class SelectedMembersTest {
  private static final Element YARD =
      new Element("yard_deck", "test_deck", "fixture.test", "yard.ae", 0, 0, null);
  private static final Element PLAIN =
      new Element("plain_deck", "test_deck", "fixture.test", "plain.ae", 0, 0, null);
  private static final Element MOVED_YARD =
      new Element("yard_deck", "test_deck", "fixture.test", "plain.ae", 0, 0, null);
  private static final Element PIER =
      new Element("pier_deck", "test_deck", "fixture.test", "pier.ae", 0, 0, null);
  private static final Element SECOND_PLAIN =
      new Element("plain_deck", "test_deck", "fixture.test", "pier.ae", 0, 0, null);
  private static final String DEFAULT_KIT = "fixture.test:kits/plain.aekit";

  private final Map<String, String> written = new HashMap<>(Map.of("yard.ae", "kits/yard.aekit"));
  // The file of each members request, in order.
  private final List<String> requests = new CopyOnWriteArrayList<>();
  private final List<Optional<String>> heard = new ArrayList<>();
  private final ElementSelection selection = new ElementSelection();
  private int version = 1;
  // How often the engine has checked the design again without a change of its text.
  private int rechecks;
  // Whether a members request is left without its reply.
  private boolean slow;
  // The replies that were left out, each to be given later.
  private final List<Runnable> late = new ArrayList<>();
  // The file whose members request fails, or null.
  private String failing;
  // How the solve of the element in each file stands.
  private final Map<String, String> solves =
      new HashMap<>(Map.of("yard.ae", "current", "plain.ae", "absent", "pier.ae", "stale"));
  // What the Inspector's listener heard of each read it was told about.
  private final List<Boolean> ended = new ArrayList<>();
  // Whether `yard_deck` is now declared in the other file.
  private boolean moved;
  // Whether `plain_deck` is no longer declared.
  private boolean gone;
  // Whether `pier.ae` declares a second `plain_deck` in place of `pier_deck`.
  private boolean twice;
  // Whether the engine is checking the design, and whether its replies are about the text before.
  private boolean checking;
  private boolean overtaken;
  private ElementInspector inspector;
  private Workspace.Selection extension;

  @BeforeEach
  void open() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var server = server();
      extension = selection.forExtension(server);
      inspector =
          new ElementInspector(
              server,
              new SchematicView(),
              selection,
              new WorkspaceClient(channel()),
              (edit, done) -> {
                throw new AssertionError("Unexpected edit");
              },
              action -> {});
      inspector.onSelectedRead(ended::add);
    });
  }

  @AfterEach
  void close() throws Exception {
    SwingUtilities.invokeAndWait(inspector::dispose);
  }

  @Test
  void aListenerHearsWhenOnlyTheDataFileChanges() throws Exception {
    select(YARD);
    onEdt(() -> extension.listen(value -> heard.add(extension.dataFile(YARD.name(), "kit"))));
    assertEquals(Optional.of("kits/yard.aekit"), dataFile(YARD));
    var before = current();

    written.put("yard.ae", "kits/other.aekit");
    changeDesign();

    assertEquals(Optional.of("kits/other.aekit"), heard.getLast());
    assertEquals(before, current(), "nothing else about the selection changed");
  }

  @Test
  void theFirstValueIsHeardWhenItArrivesAndAnUnwrittenMemberGivesItsDefault() throws Exception {
    onEdt(() -> {
      extension.listen(value -> heard.add(extension.dataFile(PLAIN.name(), "kit")));
      selection.select(PLAIN.name(), Path.of("plain.ae"));
      assertEquals(Optional.empty(), extension.dataFile(PLAIN.name(), "kit"), "not there yet");
    });
    settle();

    assertEquals(Optional.of(DEFAULT_KIT), heard.getLast());
    assertEquals(Optional.of(DEFAULT_KIT), dataFile(PLAIN));
    assertEquals(Optional.empty(), dataFile(YARD), "another element than the selected one");
    onEdt(() -> assertEquals(Optional.empty(), extension.dataFile(PLAIN.name(), "no_such_member")));
    assertEquals(List.of("plain.ae"), requests, "the Inspector's own request answers");
  }

  @Test
  void theSelectedElementIsAnsweredWhileTheInspectorHoldsAnother() throws Exception {
    select(YARD);
    onEdt(inspector::hold);
    select(PLAIN);
    assertEquals(List.of("yard.ae"), requests, "nothing is read for a member nobody asks about");
    onEdt(() -> extension.listen(value -> heard.add(extension.dataFile(PLAIN.name(), "kit"))));

    assertEquals(Optional.empty(), dataFile(PLAIN), "asked, and on its way");
    assertEquals(Optional.of(DEFAULT_KIT), heard.getLast());
    assertEquals(Optional.of(DEFAULT_KIT), dataFile(PLAIN));
    assertEquals(List.of("yard.ae", "plain.ae"), requests, "asked once");

    written.put("plain.ae", "kits/other.aekit");
    changeDesign();
    assertEquals(Optional.of("kits/other.aekit"), dataFile(PLAIN));
    assertEquals(Optional.of("kits/other.aekit"), heard.getLast());
  }

  @Test
  void anElementSelectedAgainWhileAnotherIsHeldIsAnsweredAgain() throws Exception {
    select(YARD);
    onEdt(inspector::hold);
    select(PLAIN);
    dataFile(PLAIN);
    assertEquals(Optional.of(DEFAULT_KIT), dataFile(PLAIN));

    onEdt(() -> selection.select(null));
    settle();
    select(PLAIN);

    assertEquals(Optional.of(DEFAULT_KIT), dataFile(PLAIN));
  }

  @Test
  void aValueFromOtherTextStopsAnsweringWhileItIsReadAgain() throws Exception {
    select(YARD);
    onEdt(inspector::hold);
    select(PLAIN);
    dataFile(PLAIN);
    assertEquals(Optional.of(DEFAULT_KIT), dataFile(PLAIN));

    slow = true;
    written.put("plain.ae", "kits/other.aekit");
    changeDesign();

    assertEquals(Optional.empty(), dataFile(PLAIN));
  }

  @Test
  void anElementTheInspectorShowsIsAskedForOnce() throws Exception {
    select(YARD);
    assertEquals(Optional.of("kits/yard.aekit"), dataFile(YARD));
    onEdt(inspector::hold);
    // A pick selects the element before the held pane turns to it.
    onEdt(
        () -> selection.select(PLAIN.name(), Path.of("plain.ae"), ElementSelection.Origin.PICKED));
    settle();

    assertEquals(Optional.of(DEFAULT_KIT), dataFile(PLAIN));
    assertEquals(List.of("yard.ae", "plain.ae"), requests);
  }

  @Test
  void aHeldElementThatMovedToAnotherFileIsReadWhereItIsSelected() throws Exception {
    select(YARD);
    assertEquals(Optional.of("kits/yard.aekit"), dataFile(YARD));
    onEdt(inspector::hold);

    moved = true;
    written.put("plain.ae", "kits/moved.aekit");
    changeDesign();
    select(MOVED_YARD);
    dataFile(MOVED_YARD);

    assertEquals(Optional.of("kits/moved.aekit"), dataFile(MOVED_YARD));
  }

  @Test
  void aFailedReadIsTriedAgainWhenAModuleAsksAndNotBefore() throws Exception {
    select(YARD);
    onEdt(inspector::hold);
    onEdt(() -> extension.listen(value -> heard.add(extension.dataFile(PLAIN.name(), "kit"))));
    failing = "plain.ae";

    select(PLAIN);
    settle();
    assertEquals(List.of("yard.ae", "plain.ae"), requests, "a failure asks for nothing more");

    assertEquals(Optional.empty(), dataFile(PLAIN));
    assertEquals(List.of("yard.ae", "plain.ae", "plain.ae"), requests, "one request for one ask");

    failing = null;
    dataFile(PLAIN);
    assertEquals(Optional.of(DEFAULT_KIT), dataFile(PLAIN));
    assertEquals(Optional.of(DEFAULT_KIT), heard.getLast());
    assertEquals(List.of("yard.ae", "plain.ae", "plain.ae", "plain.ae"), requests);
  }

  @Test
  void aValueFromTheSameTextStaysWhileAFailedReadIsTriedAgain() throws Exception {
    select(YARD);
    onEdt(inspector::hold);
    select(PLAIN);
    dataFile(PLAIN);
    assertEquals(Optional.of(DEFAULT_KIT), dataFile(PLAIN));
    onEdt(() -> extension.listen(value -> heard.add(extension.dataFile(PLAIN.name(), "kit"))));

    failing = "plain.ae";
    rechecks++;
    onEdt(inspector::refreshFromLanguage);
    settle();
    int failed = requests.size();
    assertEquals(
        List.of("yard.ae", "plain.ae"), requests.subList(2, failed), "both are read once more");
    heard.clear();

    dataFile(PLAIN);

    assertEquals(failed + 1, requests.size(), "one request for one ask");
    assertEquals(Optional.of(DEFAULT_KIT), dataFile(PLAIN));
    assertFalse(heard.contains(Optional.empty()), "no listener hears that the kit is gone");
  }

  @Test
  void aReadStillOutWhenTheInspectorIsDisposedIsNotPublished() throws Exception {
    select(YARD);
    onEdt(inspector::hold);
    slow = true;
    select(PLAIN);
    dataFile(PLAIN);

    onEdt(inspector::dispose);
    onEdt(() -> List.copyOf(late).forEach(Runnable::run));
    settle();

    assertEquals(Optional.empty(), dataFile(PLAIN));
  }

  @Test
  void solveStatesOfTheSelectedElementAreReadOnceTheyAreWanted() throws Exception {
    select(YARD);
    onEdt(inspector::hold);
    select(PLAIN);
    assertEquals(List.of("yard.ae"), requests, "nothing is read for a state nothing could use");
    assertEquals(Map.of(), states());

    readSolves();

    assertEquals(Map.of("solution", SolveState.ABSENT), states());
    readSolves();
    assertEquals(List.of("yard.ae", "plain.ae"), requests, "asked once");
  }

  @Test
  void aCaretBackOnTheHeldElementHasItsSolveStatesAgain() throws Exception {
    select(YARD);
    onEdt(inspector::hold);
    readSolves();
    select(PLAIN);
    assertEquals(Map.of("solution", SolveState.ABSENT), states());

    select(YARD);

    assertEquals(Map.of("solution", SolveState.CURRENT), states());
    assertEquals(List.of("yard.ae", "plain.ae"), requests, "the pane's reply answers");
  }

  @Test
  void theReplyReadApartAndThePanesOwnDoNotBothAnswer() throws Exception {
    select(YARD);
    onEdt(inspector::hold);
    readSolves();
    slow = true;
    select(PLAIN);

    // The caret is back before the read of the other element arrives.
    select(YARD);
    onEdt(() -> List.copyOf(late).forEach(Runnable::run));
    settle();

    assertEquals(Map.of("solution", SolveState.CURRENT), states());
    onEdt(() ->
        assertEquals(
            YARD.name(), inspector.selectedReply().orElseThrow().members().element().name()));
  }

  @Test
  void solveStatesOfTextThatChangedStopAnsweringWhileItIsReadAgain() throws Exception {
    select(YARD);
    onEdt(inspector::hold);
    readSolves();
    select(PLAIN);

    slow = true;
    changeDesign();

    assertEquals(Map.of(), states());
    onEdt(() -> assertTrue(inspector.selectedReply().isEmpty()));
    onEdt(() -> assertFalse(inspector.selectedReadFailed()));
    onEdt(() -> List.copyOf(late).forEach(Runnable::run));
    settle();
    assertEquals(Map.of("solution", SolveState.ABSENT), states());
  }

  @Test
  void aFailedReadOfSolveStatesIsHeardOnceAndNotAskedForAgain() throws Exception {
    select(YARD);
    onEdt(inspector::hold);
    failing = "plain.ae";
    readSolves();

    select(PLAIN);
    readSolves();
    readSolves();

    assertEquals(List.of("yard.ae", "plain.ae"), requests);
    assertEquals(List.of(true), ended);
    onEdt(() -> assertTrue(inspector.selectedReadFailed()));

    rechecks++;
    onEdt(inspector::refreshFromLanguage);
    settle();
    assertEquals(List.of(true), ended, "the same failure is not told again");

    failing = null;
    slow = true;
    changeDesign();
    onEdt(() -> assertFalse(inspector.selectedReadFailed(), "the new text is being read"));
    slow = false;
    onEdt(() -> List.copyOf(late).forEach(Runnable::run));
    settle();
    assertEquals(Map.of("solution", SolveState.ABSENT), states());
    assertEquals(List.of(true, false), ended);
    onEdt(() -> assertFalse(inspector.selectedReadFailed()));
  }

  @Test
  void aFailedReadByThePaneOfTheSelectedElementIsHeard() throws Exception {
    failing = "plain.ae";

    select(PLAIN);

    assertEquals(List.of(true), ended);
    onEdt(() -> assertTrue(inspector.selectedReadFailed()));
    failing = null;
    slow = true;
    onEdt(inspector::refresh);
    settle();
    onEdt(() -> assertFalse(inspector.selectedReadFailed(), "the pane is reading again"));
    onEdt(() -> selection.select(null));
    settle();
    onEdt(() -> assertFalse(inspector.selectedReadFailed()));
  }

  @Test
  void aLateReplyOfAnEarlierElementIsNotGivenToTheOneSelectedNow() throws Exception {
    select(YARD);
    onEdt(inspector::hold);
    readSolves();
    slow = true;
    select(PLAIN);
    select(PIER);
    assertEquals(List.of("yard.ae", "plain.ae", "pier.ae"), requests);

    answer(0);
    assertEquals(Map.of(), states());
    onEdt(() -> assertTrue(inspector.selectedReply().isEmpty()));

    answer(1);
    assertEquals(Map.of("solution", SolveState.STALE), states());
  }

  @Test
  void aReadThatACheckOvertookIsNotAFailure() throws Exception {
    select(YARD);
    onEdt(inspector::hold);
    readSolves();
    slow = true;
    overtaken = true;
    select(PLAIN);

    checking = true;
    answer(0);

    assertEquals(List.of(), ended);
    onEdt(() -> assertFalse(inspector.selectedReadFailed()));
  }

  @Test
  void aReadByThePaneThatACheckOvertookIsNotAFailure() throws Exception {
    slow = true;
    overtaken = true;
    select(PLAIN);

    checking = true;
    onEdt(() -> List.copyOf(late).forEach(Runnable::run));
    settle();

    assertEquals(List.of(), ended);
    onEdt(() -> assertFalse(inspector.selectedReadFailed()));
  }

  @Test
  void anElementThatComesBackDoesNotHaveTheStatesItWentWith() throws Exception {
    select(YARD);
    onEdt(inspector::hold);
    readSolves();
    select(PLAIN);
    assertEquals(Map.of("solution", SolveState.ABSENT), states());

    gone = true;
    changeDesign();
    gone = false;
    slow = true;
    changeDesign();

    assertEquals(Map.of(), states());
  }

  @Test
  void anElementIsFoundInTheFileItIsSelectedIn() throws Exception {
    twice = true;
    select(YARD);
    onEdt(inspector::hold);
    readSolves();

    select(SECOND_PLAIN);

    assertEquals(Map.of("solution", SolveState.STALE), states());
  }

  /// Gives the reply that was left out at `index`, in the order they were asked for.
  private void answer(int index) throws Exception {
    onEdt(late.get(index));
    settle();
  }

  private void readSolves() throws Exception {
    onEdt(inspector::readSelectedSolves);
    settle();
  }

  private Map<String, SolveState> states() throws Exception {
    var selected = current().elements();
    return selected.isEmpty() ? Map.of() : selected.getFirst().solved();
  }

  private void select(Element element) throws Exception {
    onEdt(() -> selection.select(element.name(), Path.of(element.path())));
    settle();
  }

  private Optional<String> dataFile(Element element) throws Exception {
    var value = new ArrayList<Optional<String>>();
    onEdt(() -> value.add(extension.dataFile(element.name(), "kit")));
    settle();
    return value.getFirst();
  }

  private Workspace.Selected current() throws Exception {
    var value = new ArrayList<Workspace.Selected>();
    onEdt(() -> value.add(extension.current()));
    return value.getFirst();
  }

  /// The design's text changes on disk and the engine reads it again.
  private void changeDesign() throws Exception {
    onEdt(() -> {
      version++;
      inspector.refreshFromLanguage();
    });
    settle();
  }

  private static void onEdt(Runnable work) throws Exception {
    SwingUtilities.invokeAndWait(work);
  }

  /// Lets a deferred read start, its reply arrive and what follows from it run.
  private static void settle() throws Exception {
    for (int turn = 0; turn < 4; turn++) onEdt(() -> {});
  }

  private String snapshot() {
    return String.valueOf(version % 10).repeat(64);
  }

  private LanguageServer server() {
    return (LanguageServer)
        Proxy.newProxyInstance(
            LanguageServer.class.getClassLoader(),
            new Class<?>[] {LanguageServer.class},
            (proxy, method, args) ->
                switch (method.getName()) {
                  case "state" -> LanguageServer.State.READY;
                  case "elementsSnapshot" -> Optional.of(snapshot());
                  case "connectionGeneration" -> 0L;
                  case "elementsRevision" -> (long) version;
                  case "designCheckRevision" -> (long) version + rechecks;
                  case "fileVersions" ->
                      Map.of("yard.ae", version, "plain.ae", version, "pier.ae", version);
                  case "checkingDesign" -> checking;
                  case "elements" -> elements();
                  case "components" ->
                      List.of(new LanguageServer.Component("fixture.test", "1.0", "kernel"));
                  case "elementCells" -> Optional.empty();
                  case "diagnostics" -> List.of();
                  case "toString" -> "test language server";
                  default -> throw new AssertionError("Unexpected language server call: " + method);
                });
  }

  private List<Element> elements() {
    if (moved) return List.of(MOVED_YARD);
    if (gone) return List.of(YARD, PIER);
    return List.of(YARD, PLAIN, twice ? SECOND_PLAIN : PIER);
  }

  private ServeChannel channel() {
    return new ServeChannel() {
      @Override
      public CompletableFuture<Object> request(String method, Map<String, Object> params) {
        var reply = new HashMap<String, Object>();
        reply.put("compile", 1L);
        reply.put("snapshot", snapshot());
        reply.put("versions", Map.of());
        reply.put("stale", overtaken);
        if (method.equals("ae/workspace/settings")) reply.put("groups", List.of());
        else if (method.equals("ae/workspace/members")) {
          var file = (String) params.get("path");
          requests.add(file);
          if (file.equals(failing))
            return CompletableFuture.failedFuture(new IllegalStateException("No reply."));
          var element =
              file.equals(YARD.path())
                  ? YARD
                  : file.equals(PIER.path())
                      ? twice ? SECOND_PLAIN : PIER
                      : moved ? MOVED_YARD : PLAIN;
          reply.put(
              "element",
              Map.of(
                  "name",
                  element.name(),
                  "kind",
                  element.kind(),
                  "component",
                  element.component()));
          reply.put("members", List.of(kit(written.get(file))));
          reply.put("solved", Map.of("solution", solves.get(file)));
        } else throw new AssertionError("Unexpected request: " + method);
        if (!slow) return CompletableFuture.completedFuture(reply);
        var held = new CompletableFuture<Object>();
        late.add(() -> held.complete(reply));
        return held;
      }

      @Override
      public boolean notify(String method, Map<String, Object> params, Object key) {
        return false;
      }

      @Override
      public Runnable subscribe(String method, Consumer<Map<String, Object>> listener) {
        return () -> {};
      }
    };
  }

  /// The member as the engine lists it, written or left to its default.
  private static Map<String, Object> kit(String value) {
    var member = new HashMap<String, Object>();
    member.put("name", "kit");
    member.put("type", "DATA_FILE");
    member.put("presence", "optional");
    member.put("words", null);
    member.put("fields", null);
    member.put("default", DEFAULT_KIT);
    var at = Map.of("line", 0L, "character", 0L);
    member.put("value", value);
    member.put("range", value == null ? null : Map.of("start", at, "end", at));
    return member;
  }
}
