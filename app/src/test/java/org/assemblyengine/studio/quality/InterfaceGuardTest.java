package org.assemblyengine.studio.quality;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Keeps dialog, button, tab, panel, row and pane layout policy in the shared interface primitives,
/// and logging in Studio's log.
class InterfaceGuardTest {
  private static final String UI = "org/assemblyengine/studio/ui/";

  private static final Pattern DIALOG =
      Pattern.compile(
          "new\\s+(JDialog|JWindow|Dialog|FileDialog|JFileChooser)\\s*\\(|extends\\s+(JDialog|JWindow|Dialog)\\b|JOptionPane|\\.createDialog\\(");
  private static final Pattern BUTTON =
      Pattern.compile(
          "new\\s+(JButton|JToggleButton)\\s*\\(|extends\\s+(JButton|JToggleButton)\\b");
  private static final Pattern DATE =
      Pattern.compile(
          "DateTimeFormatter|SimpleDateFormat|\\bDateFormat\\b|\\.ofPattern\\(|ofLocalized(Date|Time)|%t[YFTBbDRc]|LocalDateTime|ZonedDateTime|\\.atZone\\(");
  private static final Pattern TAB =
      Pattern.compile(
          "new\\s+JTabbedPane\\s*\\("
              + "|TABBED_PANE_(TAB_(TYPE|HEIGHT|INSETS|WIDTH_MODE)|MINIMUM_TAB_WIDTH)");
  private static final Pattern TAB_SUBCLASS =
      Pattern.compile("extends\\s+(javax\\.swing\\.)?JTabbedPane\\b");

  private static final Pattern JDK_LOGGER = Pattern.compile("System\\.(Logger|getLogger)\\b");

  /// A straight apostrophe inside a word, in a string.
  private static final Pattern APOSTROPHE =
      Pattern.compile("\"(?:\\\\.|[^\"\\\\])*?[A-Za-z0-9]'[a-z](?:\\\\.|[^\"\\\\])*\"");

  private static final Pattern PANEL =
      Pattern.compile(
          "new\\s+(javax\\.swing\\.)?(JPanel|JLayeredPane)\\s*\\("
              + "|extends\\s+(javax\\.swing\\.)?(JPanel|JLayeredPane)\\b");
  private static final Map<String, List<String>> PANE_PRIMITIVES =
      Map.ofEntries(
          Map.entry("workspace/SiteTree.java", List.of("PaneContent", "ListRows")),
          Map.entry(
              "workspace/findings/AllFindings.java", List.of("Popover", "ListRows", "Buttons")),
          Map.entry(
              "workspace/findings/FindingCard.java", List.of("DesignMessagePanel", "Buttons")),
          Map.entry("workspace/inspector/DesignMessagePanel.java", List.of("Prose", "Buttons")),
          Map.entry(
              "workspace/run/RunPane.java",
              List.of("PaneContent", "ListRows", "EmptyState", "Buttons")),
          Map.entry(
              "workspace/inspector/ElementInspector.java",
              List.of("PaneContent", "Tabs", "EmptyState", "Buttons")),
          Map.entry(
              "workspace/agent/AgentPanel.java", List.of("PaneContent", "EmptyState", "Buttons")),
          Map.entry(
              "workspace/review/ReviewPane.java",
              List.of("PaneContent", "ListRows", "EmptyState", "Buttons")),
          Map.entry(
              "workspace/annotations/AnnotationsPanel.java",
              List.of("PaneContent", "ListRows", "EmptyState", "Buttons")),
          Map.entry(
              "workspace/plan/PlanPane.java",
              List.of("PaneContent", "Tabs", "EmptyState", "Buttons")),
          Map.entry("workspace/plan/ReceiptSummary.java", List.of("PaneContent", "Buttons")),
          Map.entry(
              "workspace/editor/EditorPanel.java", List.of("PaneContent", "EmptyState", "Tabs")),
          Map.entry("workspace/editor/FileTabs.java", List.of("Tabs")),
          Map.entry("shell/WelcomePanel.java", List.of("PaneContent")),
          Map.entry("shell/RecentSiteList.java", List.of("EmptyState", "Buttons")),
          Map.entry("shell/StartRoutes.java", List.of("Buttons")),
          Map.entry("view3d/View3dPane.java", List.of("PaneContent", "Buttons")),
          Map.entry("view3d/SceneCards.java", List.of("PaneContent", "EmptyState", "Buttons")),
          Map.entry("view3d/ModeBar.java", List.of("PaneContent", "Tabs", "Buttons")),
          Map.entry("view3d/SlicePane.java", List.of("PaneContent", "EmptyState", "Buttons")));

  @Test
  void dialogsAndFilePickersAreCreatedOnlyByTheirPrimitives() throws Exception {
    assertEquals(
        List.of(),
        // DialogScaffold's own window class is the third: only the scaffold can create it.
        violations(
            DIALOG,
            UI + "DialogScaffold.java",
            UI + "SeeThroughDialog.java",
            UI + "FilePickers.java"));
  }

  @Test
  void buttonsAreCreatedOnlyByButtons() throws Exception {
    assertEquals(List.of(), violations(BUTTON, UI + "Buttons.java"));
  }

  /// The log writes its times for a file that people send on, so they are not interface text.
  @Test
  void datesAreFormattedOnlyByDates() throws Exception {
    assertEquals(
        List.of(),
        violations(DATE, UI + "Dates.java", "org/assemblyengine/logging/LogWriter.java"));
  }

  @Test
  void tabsAreCreatedAndStyledOnlyByTabs() throws Exception {
    assertEquals(List.of(), violations(TAB, UI + "Tabs.java"));
  }

  /// The file strip is a subclass because it takes the pointer before Swing selects a tab. Its look
  /// still comes from Tabs: it may set no tab style of its own, and it must ask for the shared one.
  @Test
  void onlyTheFileStripExtendsTheTabbedPane() throws Exception {
    assertEquals(
        List.of(),
        violations(
            TAB_SUBCLASS,
            UI + "Tabs.java",
            "org/assemblyengine/studio/workspace/editor/FileTabs.java"));
  }

  @Test
  void panelsAreCreatedOnlyByStudioPanelAndStudioLayers() throws Exception {
    var found = violations(PANEL, UI + "StudioPanel.java", UI + "StudioLayers.java");
    assertTrue(
        found.isEmpty(),
        () ->
            "Build panels from StudioPanel and layered panes from StudioLayers, so a hidden"
                + " component says nothing to a screen reader:\n"
                + String.join("\n", found));
  }

  /// The agent's instructions are read by a model, so they are not interface text.
  @Test
  void interfaceTextUsesTypographicApostrophes() throws Exception {
    assertEquals(
        List.of(),
        violations(APOSTROPHE, "org/assemblyengine/studio/agent/AgentPolicy.java"),
        "Write ’ in text people read");
  }

  /// The JDK's own logger prints past Studio's log.
  @Test
  void nothingUsesTheJdksLogger() throws Exception {
    assertEquals(List.of(), violations(JDK_LOGGER), "Log through SLF4J, which writes Studio's log");
  }

  @Test
  void builtInPanesUseTheirSharedPrimitives() throws Exception {
    var found = new ArrayList<String>();
    for (var pane : PANE_PRIMITIVES.entrySet()) {
      var file =
          StudioSources.roots().stream()
              .map(root -> root.resolve("org/assemblyengine/studio").resolve(pane.getKey()))
              .filter(Files::isRegularFile)
              .findFirst()
              .orElseThrow();
      var source = code(Files.readString(file));
      for (var primitive : pane.getValue()) {
        if (!Pattern.compile("\\b" + primitive + "\\s*(?:\\.|\\()").matcher(source).find()) {
          found.add(pane.getKey() + " requires " + primitive);
        }
      }
    }
    assertEquals(List.of(), found.stream().sorted().toList());
  }

  @Test
  void theRulesRecognizeWhatTheyForbid(@TempDir Path dir) throws Exception {
    var source =
        """
        class Bad {
          Object a = new JDialog(owner, "x");
          Object b = JOptionPane.showMessageDialog(null, "x");
          Object c = new JButton("x");
          class Mine extends JToggleButton {}
          Object d = DateTimeFormatter.ofPattern("d MMM");
          Object e = new JTabbedPane();
          Object f = FlatClientProperties.TABBED_PANE_TAB_WIDTH_MODE;
          class Strip extends javax.swing.JTabbedPane {}
          Object g = new JPanel(new BorderLayout());
          class Row extends javax.swing.JPanel {}
          Object h = new JLayeredPane();
          class Layers extends JLayeredPane {}
          Object i = new StudioPanel();
          String j = "Studio couldn't" + "a shell's ' quote";
          String k = "Studio couldn’t" + "sh -c 'ae'";
          Object l = System.getLogger("x");
          System.Logger m;
          // a comment about JOptionPane and new JButton("x") is not code
          /// nor is this one, about SimpleDateFormat
        }
        """;
    Files.writeString(dir.resolve("Bad.java"), source);
    assertEquals(2, count(DIALOG, dir));
    assertEquals(2, count(BUTTON, dir));
    assertEquals(1, count(DATE, dir));
    assertEquals(2, count(TAB, dir));
    assertEquals(1, count(TAB_SUBCLASS, dir));
    assertEquals(4, count(PANEL, dir));
    assertEquals(1, count(APOSTROPHE, dir));
    assertEquals(2, count(JDK_LOGGER, dir));
    assertTrue(!code("  // JOptionPane here\n  int x;").contains("JOptionPane"));
  }

  private static long count(Pattern rule, Path root) throws Exception {
    long hits = 0;
    for (var file : sources(root)) {
      for (var line : code(Files.readString(file)).split("\n")) {
        if (rule.matcher(line).find()) hits++;
      }
    }
    return hits;
  }

  private static List<String> violations(Pattern rule, String... allowed) throws Exception {
    var found = new ArrayList<String>();
    for (var root : StudioSources.roots()) {
      for (var file : sources(root)) {
        String relative = root.relativize(file).toString().replace('\\', '/');
        if (Arrays.stream(allowed).anyMatch(relative::endsWith)) continue;
        // The vendored docking library is not the interface Studio builds.
        if (relative.startsWith("io/github/")) continue;
        var lines = code(Files.readString(file)).split("\n");
        for (int index = 0; index < lines.length; index++) {
          if (rule.matcher(lines[index]).find()) {
            found.add(root.relativize(file) + ":" + (index + 1) + ": " + lines[index].strip());
          }
        }
      }
    }
    return found;
  }

  private static List<Path> sources(Path root) throws Exception {
    try (Stream<Path> files = Files.walk(root)) {
      var sources = files.filter(path -> path.toString().endsWith(".java")).toList();
      assertTrue(!sources.isEmpty(), "no sources under " + root);
      return sources;
    }
  }

  /// The source without whole line comments, where the rules' words may appear as prose.
  private static String code(String source) {
    var kept = new ArrayList<String>();
    for (var line : source.split("\n", -1)) {
      var stripped = line.strip();
      kept.add(
          stripped.startsWith("//") || stripped.startsWith("*") || stripped.startsWith("/*")
              ? ""
              : line);
    }
    return String.join("\n", kept);
  }
}
