package org.assemblyengine.studio.testkit;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.LiteralTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.NewClassTree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.Trees;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.ToolProvider;

/// Syntax-based token checks shared by Studio and extension tests. Requires a full JDK. As in
/// Studio's own check, aliases, constants and indirect/computed values still need review.
public final class TokenLint {
  private static final ThemeTokens CATALOG = new ThemeTokens("dark", ignored -> () -> {});

  private TokenLint() {}

  public static void assertUsesTokens(Path... roots) throws IOException {
    var errors = scan(roots);
    assertTrue(errors.isEmpty(), () -> String.join("\n", errors));
  }

  public static List<String> scan(Path... roots) throws IOException {
    assertTrue(roots.length > 0, "At least one production source root is required");
    var errors = new ArrayList<String>();
    for (var root : roots) {
      for (var file : sources(root))
        errors.addAll(inspect(file.toString(), Files.readString(file)));
    }
    return List.copyOf(errors);
  }

  public static List<Path> sources(Path root) throws IOException {
    assertTrue(Files.isDirectory(root), "production source root is missing: " + root);
    try (var files = Files.walk(root)) {
      var sources =
          files
              .filter(Files::isRegularFile)
              .filter(path -> path.toString().endsWith(".java"))
              .sorted()
              .toList();
      assertTrue(!sources.isEmpty(), "production source root contains no Java sources: " + root);
      return sources;
    }
  }

  public static List<String> inspect(String name, String source) throws IOException {
    var compiler = ToolProvider.getSystemJavaCompiler();
    if (compiler == null) throw new IllegalStateException("Token lint requires a full JDK");
    var input =
        new SimpleJavaFileObject(
            URI.create("string:///" + Path.of(name).getFileName()), JavaFileObject.Kind.SOURCE) {
          @Override
          public CharSequence getCharContent(boolean ignoreEncodingErrors) {
            return source;
          }
        };
    var diagnostics = new DiagnosticCollector<JavaFileObject>();
    try (var manager = compiler.getStandardFileManager(diagnostics, null, null)) {
      var task =
          (JavacTask)
              compiler.getTask(
                  null, manager, diagnostics, List.of("-proc:none"), null, List.of(input));
      CompilationUnitTree unit = task.parse().iterator().next();
      var errors = new ArrayList<String>();
      for (var diagnostic : diagnostics.getDiagnostics()) {
        if (diagnostic.getKind() == javax.tools.Diagnostic.Kind.ERROR) {
          errors.add(
              name
                  + ":"
                  + diagnostic.getLineNumber()
                  + ": "
                  + diagnostic.getMessage(java.util.Locale.ROOT));
        }
      }
      var trees = Trees.instance(task);
      boolean awtColor =
          unit.getImports().stream()
              .anyMatch(i ->
                  i.getQualifiedIdentifier().toString().equals("java.awt.Color")
                      || i.getQualifiedIdentifier().toString().equals("java.awt.*"));
      boolean staticTheme =
          unit.getImports().stream()
              .anyMatch(i ->
                  i.isStatic()
                      && i.getQualifiedIdentifier()
                          .toString()
                          .startsWith("org.assemblyengine.studio.theme.StudioTheme."));
      var tokenReceivers = new HashSet<String>();
      new TreePathScanner<Void, Void>() {
        @Override
        public Void visitVariable(VariableTree node, Void unused) {
          String type = node.getType() == null ? "" : node.getType().toString();
          String initializer = String.valueOf(node.getInitializer());
          if (type.equals("Tokens")
              || type.equals("org.assemblyengine.studio.api.Tokens")
              || type.equals("var") && initializer.endsWith(".tokens()"))
            tokenReceivers.add(node.getName().toString());
          return super.visitVariable(node, unused);
        }
      }.scan(unit, null);
      new TreePathScanner<Void, Void>() {
        private void error(com.sun.source.tree.Tree tree, String message) {
          long position = trees.getSourcePositions().getStartPosition(unit, tree);
          errors.add(name + ":" + unit.getLineMap().getLineNumber(position) + ": " + message);
        }

        @Override
        public Void visitNewClass(NewClassTree node, Void unused) {
          String type = node.getIdentifier().toString();
          if ((type.equals("java.awt.Color") || awtColor && type.equals("Color"))
              && node.getArguments().stream().anyMatch(arg -> arg instanceof LiteralTree))
            error(node, "literal color: use a color token");
          return super.visitNewClass(node, unused);
        }

        @Override
        public Void visitMethodInvocation(MethodInvocationTree node, Void unused) {
          String method = node.getMethodSelect().toString();
          if (method.startsWith("org.assemblyengine.studio.theme.StudioTheme."))
            method = method.substring("org.assemblyengine.studio.theme.".length());
          else if (staticTheme && !method.contains(".")) method = "StudioTheme." + method;
          if ((method.equals("Color.decode") && awtColor || method.equals("java.awt.Color.decode"))
              && !node.getArguments().isEmpty()
              && node.getArguments().getFirst() instanceof LiteralTree)
            error(node, "literal color: use a color token");
          String helper = method;
          int dot = method.lastIndexOf('.');
          if (dot >= 0
              && (tokenReceivers.contains(method.substring(0, dot))
                  || method.substring(0, dot).endsWith(".tokens()")))
            helper = "Tokens." + method.substring(dot + 1);
          if (!node.getArguments().isEmpty()
              && node.getArguments().getLast() instanceof LiteralTree literal) {
            if (literal.getValue() instanceof Number
                && List.of(
                        "StudioTheme.ui",
                        "StudioTheme.mono",
                        "StudioTheme.px",
                        "Tokens.size",
                        "Tokens.type")
                    .contains(helper)) {
              error(
                  node,
                  "literal "
                      + (helper.endsWith("size") || helper.endsWith("px") ? "pixel" : "font")
                      + " size: use a token");
            }
            String kind =
                switch (helper) {
                  case "StudioTheme.px", "Tokens.size" -> "pixel";
                  case "StudioTheme.font", "Tokens.type" -> "type";
                  case "StudioTheme.color",
                      "StudioTheme.hex",
                      "StudioTheme.fg",
                      "StudioTheme.bg",
                      "Tokens.color" ->
                      "color";
                  default -> "";
                };
            if (!kind.isEmpty() && literal.getValue() instanceof String token) {
              try {
                switch (kind) {
                  case "pixel" -> CATALOG.size(token);
                  case "type" -> CATALOG.type(token);
                  case "color" -> CATALOG.color(token);
                  default -> throw new AssertionError(kind);
                }
              } catch (IllegalArgumentException | NullPointerException e) {
                error(node, "unknown " + kind + " token: " + token);
              }
            }
          }
          return super.visitMethodInvocation(node, unused);
        }
      }.scan(unit, null);
      return List.copyOf(errors);
    }
  }
}
