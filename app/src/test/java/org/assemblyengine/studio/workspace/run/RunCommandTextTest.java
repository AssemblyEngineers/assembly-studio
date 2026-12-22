package org.assemblyengine.studio.workspace.run;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import java.util.List;
import org.assemblyengine.studio.cli.Invocation;
import org.junit.jupiter.api.Test;

/// The Run pane shortens the two path lines of a preview and nothing else. The home folder is a
/// synthetic one, never the account's.
class RunCommandTextTest {
  private static final Path HOME = Path.of("/home/tester");

  @Test
  void theWorkingDirectoryAndExecutableUnderHomeUseTilde() {
    var preview =
        new Invocation(
                HOME.resolve("bin/ae"),
                HOME.resolve("Developer/site"),
                List.of("--json", "/home/tester/Developer/site"))
            .preview();
    assertEquals(
        "Executable: \"~/bin/ae\"\n"
            + "Working directory: \"~/Developer/site\"\n"
            + "Arguments:\n"
            + "\"--json\"\n"
            + "\"/home/tester/Developer/site\"",
        RunCommandText.forDisplay(preview, HOME));
  }

  @Test
  void pathsOutsideHomeAndSiblingsAreUnchanged() {
    var preview =
        new Invocation(
                Path.of("/usr/local/bin/ae"), Path.of("/home/tester2/site"), List.of("fetch"))
            .preview();
    assertEquals(preview, RunCommandText.forDisplay(preview, HOME));
  }

  @Test
  void homeItselfIsTilde() {
    var preview = new Invocation(Path.of("/usr/local/bin/ae"), HOME, List.of()).preview();
    assertEquals(
        "Executable: \"/usr/local/bin/ae\"\nWorking directory: \"~\"\nArguments:",
        RunCommandText.forDisplay(preview, HOME));
  }

  @Test
  void aHomeThatQuotingChangesLeavesTheCommandAlone() {
    var home = Path.of("/home/te\"ster");
    var preview =
        new Invocation(Path.of("/usr/local/bin/ae"), home.resolve("site"), List.of()).preview();
    assertEquals(preview, RunCommandText.forDisplay(preview, home));
  }

  @Test
  void aSelectionOfTheShownTextGivesTheExactTextItStandsFor() {
    var preview =
        new Invocation(HOME.resolve("bin/ae"), HOME.resolve("site"), List.of("fetch")).preview();
    var shown = RunCommandText.shown(preview, HOME);
    var text = shown.text();
    assertEquals(preview, shown.exact(0, text.length()));
    int second = text.indexOf("~", text.indexOf("~") + 1);
    assertEquals("/home/tester/site", shown.exact(second, text.indexOf("\"", second)));
    assertEquals("/site", shown.exact(second + 1, text.indexOf("\"", second)));
    assertEquals("Arguments:", shown.exact(text.indexOf("Arg"), text.indexOf("Arg") + 10));
    assertEquals("", shown.exact(3, 3));
  }
}
