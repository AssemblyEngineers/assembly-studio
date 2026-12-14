package org.assemblyengine.studio.quality;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.source.tree.LiteralTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreeScanner;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;

class InterfaceTextTest {
  private static final Pattern JARGON =
      Pattern.compile(
          "(?i)\\b(retained observation|reconciliation|unverified|provenance|evidence|observations?|"
              + "termination is unconfirmed|historical|freshness|catalog entry|stale|context|bind|bound|"
              + "lease|artifacts?|invocation|memory only|evicted|language service|local tools|local editing is available)\\b");
  // These are wire values, not Studio-authored messages. Changing them breaks protocol matching.
  private static final Set<String> WIRE_VALUES = Set.of("Context rejected");

  @Test
  void studioAuthoredSentencesFollowTheVoiceGuide() throws Exception {
    var files = new ArrayList<Path>();
    for (var root : StudioSources.roots())
      files.addAll(org.assemblyengine.studio.testkit.TokenLint.sources(root));
    var violations = new ArrayList<String>();
    var compiler = ToolProvider.getSystemJavaCompiler();
    try (var manager = compiler.getStandardFileManager(null, Locale.ROOT, null)) {
      var sources = manager.getJavaFileObjectsFromPaths(files);
      var task =
          (JavacTask) compiler.getTask(null, manager, null, List.of("-proc:none"), null, sources);
      for (var unit : task.parse()) {
        new TreeScanner<Void, Void>() {
          @Override
          public Void visitLiteral(LiteralTree tree, Void unused) {
            if (tree.getValue() instanceof String text
                && prose(text)
                && JARGON.matcher(text).find())
              violations.add(unit.getSourceFile().getName() + ": " + text);
            return null;
          }
        }.scan(unit, null);
      }
    }
    assertTrue(violations.isEmpty(), String.join("\n", violations));
  }

  private static boolean prose(String text) {
    if (WIRE_VALUES.contains(text) || text.isBlank()) return false;
    if (text.startsWith("ae ") || text.startsWith("--") || text.contains("org.assemblyengine."))
      return false;
    // Single lowercase names are protocol keys, resource ids or paths, not sentences.
    return text.chars().anyMatch(Character::isWhitespace) || Character.isUpperCase(text.charAt(0));
  }
}
