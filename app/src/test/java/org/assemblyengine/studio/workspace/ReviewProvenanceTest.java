package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.demo.ReviewEngineReplies;
import org.assemblyengine.studio.lsp.EngineWaits;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.serve.DesignCellsFile;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ReviewProvenanceTest {
  private static final Path DESIGN = Path.of("grade.ae");
  private static final Path AUXILIARY = Path.of("landform.ae");
  private static final Path PLATFORM = Path.of("platform.ae");
  private static final String AUXILIARY_SAVED = "# A separate design file.\n";
  private static final String UNCOUNTED = "Cell counts are not known yet";
  private static final String CHECKED = "Checked as proposed. No findings in the changed files.";

  @TempDir Path temporary;
  private EarthworksWorkspaceFixture fixture;
  private WorkspaceView view;
  private LanguageServerSession engine;

  @AfterEach
  void close() throws Exception {
    if (view != null) SwingUtilities.invokeAndWait(view::dispose);
    else if (engine != null) engine.close();
  }

  @Test
  void countsWaitForTheSameCompileAsThePublishedCheck() throws Exception {
    var replies = new ReviewEngineReplies();
    makeSite();
    write(PLATFORM, cells("platform", 1, "air"));
    open(replies);
    propose(PLATFORM, cells("platform", 2, "air"));
    awaitState(() -> cellsInReview("platform") == 2 && counts().isEmpty(), "the first comparison");
    replies.manualRefresh();

    try (var earlier = replies.hold()) {
      var compileA = changeOverlay(cells("extra", 2, "air"));
      refresh();
      assertEquals(compileA, earlier.compile().get(20, TimeUnit.SECONDS));

      try (var current = replies.hold()) {
        var compileB = changeOverlay(cells("extra", 4, "stone"));
        assertTrue(engine.diagnostics().stream().anyMatch(f -> "extra".equals(f.namedPart())));
        earlier.deliver();
        awaitState(() -> cellsInReview("extra") == 2, "the cached cells from the earlier check");
        assertFalse(onEdt(this::afterNote).isBlank(), "the cached cells need a caution");
        assertEquals(UNCOUNTED, onEdt(this::counts));
        assertEquals(ProposalFiles.elsewhereText(1), onEdt(this::elsewhere));

        refresh();
        assertEquals(compileB, current.compile().get(20, TimeUnit.SECONDS));
        current.deliver();
        awaitState(() -> cellsInReview("extra") == 4, "the cells from the current check");
        assertEquals("", onEdt(this::afterNote));
        assertEquals("", onEdt(this::counts));
      }
    }
  }

  @Test
  void anUnchangedFileWithUnsavedEditsCannotSupplyTheSavedFileVerdict() throws Exception {
    makeSite();
    var saved = Files.readString(fixture.site().resolve(DESIGN));
    int declaration = saved.indexOf("landform berm");
    assertTrue(declaration > 0);
    open(null);
    SwingUtilities.invokeAndWait(() -> view.editorPanel().open(AUXILIARY));
    awaitState(
        () -> AUXILIARY.equals(view.editorPanel().currentFile()) && !view.editorPanel().isBusy(),
        "the unchanged design file to open");
    propose(DESIGN, saved.substring(0, declaration) + cells("platform", 2, "air"));

    awaitState(() -> hasVisibleFindings() && check().contains("finding"), "the saved-file finding");
    assertTrue(engine.diagnostics().stream().anyMatch(f -> f.message().contains("berm")));
    SwingUtilities.invokeAndWait(
        () -> view.editorPanel().selectedEditor().area().append(saved.substring(declaration)));
    EngineWaits.await(
        engine,
        () -> engine.designCurrent() && engine.diagnostics().isEmpty(),
        "the live check to use the declaration from the open file");
    refresh();
    awaitState(
        () -> cellsInReview("platform") == 2 && (CHECKED.equals(check()) || findingsAreStale()),
        "the Review publication of the check with the open file");

    assertEquals(AUXILIARY_SAVED, Files.readString(fixture.site().resolve(AUXILIARY)));
    assertEquals(
        List.of(DESIGN.toString()),
        onEdt(() -> view.proposals().review().files().stream().map(file -> file.path()).toList()));
    assertFalse(CHECKED.equals(onEdt(this::check)), "Review must withhold the saved-file verdict");
    assertTrue(onEdt(this::findingsAreStale));
    assertEquals(onEdt(this::check), onEdt(this::afterNote));
    assertEquals(UNCOUNTED, onEdt(this::counts));

    SwingUtilities.invokeAndWait(() -> view.run("file.save"));
    awaitState(() -> CHECKED.equals(check()) && counts().isEmpty(), "the saved proposal's verdict");
    assertFalse(onEdt(this::hasVisibleFindings));
  }

  private void makeSite() throws Exception {
    fixture = EarthworksWorkspaceFixture.copy(temporary);
    write(AUXILIARY, AUXILIARY_SAVED);
  }

  private void open(ReviewEngineReplies replies) throws Exception {
    var model = DemoSite.openLocal(fixture.site());
    engine = (LanguageServerSession) model.lsp();
    if (replies != null) {
      var command = List.of(fixture.executable().toString(), "serve");
      engine.connect(command, fixture.site());
      model = replies.site(fixture.site(), engine);
    }
    view = fixture.open(Theme.DARK, model);
    WorkspaceTestSupport.awaitLoaded(view);
    onEdt(view::extensionSession).ready().get(20, TimeUnit.SECONDS);
    fixture.selectStoredInputs(engine);
    EngineWaits.await(engine, engine::designCurrent, "the initial design check");
    awaitState(() -> view.proposals().agentTurnUnavailableReason() == null, "agent turn admission");
  }

  private void propose(Path file, String text) throws Exception {
    var turn = onEdt(() -> view.proposals().prepareAgentTurn()).get(20, TimeUnit.SECONDS);
    write(file, text);
    onEdt(() -> view.proposals().finishAgentTurn(turn)).get(20, TimeUnit.SECONDS);
    awaitState(view.view3dPane()::comparisonShowing, "the proposal comparison");
  }

  private void refresh() throws Exception {
    SwingUtilities.invokeAndWait(() -> view.run(ProposalController.REFRESH));
  }

  private String changeOverlay(String source) throws Exception {
    var previous = engine.elementsSnapshot().orElseThrow();
    if (engine.buffer(AUXILIARY).isPresent()) engine.changeDocument(AUXILIARY, source);
    else engine.openDocument(AUXILIARY, source);
    EngineWaits.await(
        engine,
        () -> engine.designCurrent() && !engine.elementsSnapshot().orElseThrow().equals(previous),
        "the engine to check the new version");
    return engine.elementsSnapshot().orElseThrow();
  }

  private String check() {
    return WorkspaceTestSupport.component(named(view, "agentDecision"), JTextComponent.class)
        .getText();
  }

  private String elsewhere() {
    return text("agentFindingsElsewhere").getText();
  }

  private JTextComponent text(String name) {
    return (JTextComponent) named(view, name);
  }

  private String afterNote() {
    return view.view3dPane().reviewSaysForTest(false);
  }

  private String counts() {
    return ((JLabel) named(view, "reviewCellResult")).getText();
  }

  private boolean hasVisibleFindings() {
    var section = named(view, "agentFindingSection");
    return section != null && section.isVisible();
  }

  private boolean findingsAreStale() {
    var note = named(view, "agentFindingsStanding");
    return note != null && note.isVisible();
  }

  private long cellsInReview(String element) {
    var review = view.proposals().review();
    if (review == null) return 0;
    return review.after().stream()
        .flatMap(cells -> cells.runs().stream())
        .filter(run -> run.elements().contains(element))
        .mapToLong(DesignCellsFile.Run::length)
        .sum();
  }

  private void write(Path file, String text) throws Exception {
    Files.writeString(fixture.site().resolve(file), text);
  }

  private static String cells(String name, int width, String block) {
    int z = name.equals("platform") ? 1 : 2;
    return """
    cells %s {
      box = { min = [0, 8, %d] max = [%d, 8, %d] }
      block = "minecraft:%s"
    }
    """
        .formatted(name, z, width - 1, z, block);
  }
}
