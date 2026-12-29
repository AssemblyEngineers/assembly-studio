package org.assemblyengine.studio.testkit;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.LiteralTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.NewClassTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.Trees;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.ToolProvider;
import org.jspecify.annotations.Nullable;

/// Checks Java source for recognized uses of literal colors, sizes and font sizes, and checks
/// literal token names against the bundled Studio catalog. Requires a full JDK. The check parses
/// source without type resolution, so aliases, constants and computed values need separate review.
///
/// Token names written as literals are also checked in `new` expressions of
/// [org.assemblyengine.studio.api.Viewport.Label],
/// [org.assemblyengine.studio.api.Viewport.Outline], the styled
/// [org.assemblyengine.studio.api.Viewport.Line] and
/// [org.assemblyengine.studio.api.ProfileSource.Band]. The records that predate these are not, so
/// that source which passed before still passes.
public final class TokenLint {
  private static final ThemeTokens CATALOG = new ThemeTokens("dark", ignored -> () -> {});

  private TokenLint() {}

  /// A `studio-api` record whose constructor takes token names, and the kind of token at each
  /// position that does.
  private record TokenRecord(
      String owner, String name, int arguments, Map<Integer, TokenKind> tokens) {}

  private static final String API = "org.assemblyengine.studio.api.";

  private static final List<TokenRecord> RECORDS =
      List.of(
          new TokenRecord("Viewport", "Label", 4, Map.of(2, TokenKind.COLOR, 3, TokenKind.TYPE)),
          new TokenRecord("Viewport", "Outline", 5, Map.of(2, TokenKind.COLOR, 3, TokenKind.PIXEL)),
          // Five arguments, so that the four of the older constructor do not match.
          new TokenRecord("Viewport", "Line", 5, Map.of(2, TokenKind.COLOR, 3, TokenKind.PIXEL)),
          new TokenRecord("ProfileSource", "Band", 4, Map.of(3, TokenKind.COLOR)));

  /// Fails a test with the diagnostics from [#scan(Path...)].
  ///
  /// @param roots one or more directories containing production Java sources
  /// @throws IOException if a directory cannot be walked or a source cannot be read or inspected
  /// @throws java.io.UncheckedIOException if an I/O failure occurs during traversal
  /// @throws AssertionError if no roots are supplied, a root is not a directory or has no Java
  ///   files, or the scan reports diagnostics
  public static void assertUsesTokens(Path... roots) throws IOException {
    var errors = scan(roots);
    assertTrue(errors.isEmpty(), () -> String.join("\n", errors));
  }

  /// Recursively checks UTF-8 Java sources in the order of the supplied roots, sorting files within
  /// each root by path.
  ///
  /// @param roots one or more directories containing production Java sources
  /// @return immutable parse errors and token diagnostics with source paths and line numbers, empty
  ///   if the inspected sources pass
  /// @throws IOException if a directory cannot be walked or a source cannot be read or inspected
  /// @throws java.io.UncheckedIOException if an I/O failure occurs during traversal
  /// @throws AssertionError if no roots are supplied or any root has no Java files or is not a
  ///   directory
  public static List<String> scan(Path... roots) throws IOException {
    assertTrue(roots.length > 0, "At least one production source root is required");
    var errors = new ArrayList<String>();
    for (var root : roots) {
      for (var file : sources(root))
        errors.addAll(inspect(file.toString(), Files.readString(file)));
    }
    return List.copyOf(errors);
  }

  /// Lists regular files ending in `.java` beneath a source root, without descending into linked
  /// directories.
  ///
  /// @param root directory to search recursively
  /// @return an immutable list of source paths in natural path order
  /// @throws IOException if opening the directory walk fails
  /// @throws java.io.UncheckedIOException if an I/O failure occurs during traversal
  /// @throws AssertionError if the path is not a directory or contains no Java sources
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

  /// Checks one Java compilation unit from memory. Reports syntax errors alongside any token
  /// diagnostics that can be found in the parsed source.
  ///
  /// @param name source path or file name used in diagnostics. The final segment is used as a URI
  ///   path, so use a name such as `SelectionPane.java`
  /// @param source complete Java source text, which may refer to types outside the unit
  /// @return an immutable list of diagnostics with the supplied name and one-based line numbers,
  ///   with syntax errors first
  /// @throws IOException if the compiler encounters an I/O failure
  /// @throws IllegalStateException if no system Java compiler is available
  /// @throws IllegalArgumentException if the file name is invalid as a source URI path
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
      var errors = parseErrors(name, diagnostics);
      new TokenScanner(name, unit, Trees.instance(task), errors).scan(unit, null);
      return List.copyOf(errors);
    }
  }

  private static List<String> parseErrors(
      String name, DiagnosticCollector<JavaFileObject> diagnostics) {
    var errors = new ArrayList<String>();
    for (var diagnostic : diagnostics.getDiagnostics()) {
      if (diagnostic.getKind() == Diagnostic.Kind.ERROR) {
        errors.add(
            name + ":" + diagnostic.getLineNumber() + ": " + diagnostic.getMessage(Locale.ROOT));
      }
    }
    return errors;
  }

  /// Collect receiver names before checking calls so a field declared later is still recognized.
  private static Set<String> tokenReceivers(CompilationUnitTree unit) {
    var names = new HashSet<String>();
    new TreePathScanner<Void, Void>() {
      @Override
      public Void visitVariable(VariableTree node, Void unused) {
        String type = node.getType() == null ? "" : node.getType().toString();
        String initializer = String.valueOf(node.getInitializer());
        if (type.equals("Tokens")
            || type.equals("org.assemblyengine.studio.api.Tokens")
            || type.equals("var") && initializer.endsWith(".tokens()"))
          names.add(node.getName().toString());
        return super.visitVariable(node, unused);
      }
    }.scan(unit, null);
    return names;
  }

  private static Set<String> declaredTypes(CompilationUnitTree unit) {
    var names = new HashSet<String>();
    new TreePathScanner<Void, Void>() {
      @Override
      public Void visitClass(ClassTree node, Void unused) {
        names.add(node.getSimpleName().toString());
        return super.visitClass(node, unused);
      }
    }.scan(unit, null);
    return names;
  }

  private static final class TokenScanner extends TreePathScanner<Void, Void> {
    private static final String THEME_PACKAGE = "org.assemblyengine.studio.theme.";

    private final String name;
    private final CompilationUnitTree unit;
    private final Trees trees;
    private final List<String> errors;
    private final boolean awtColor;
    private final boolean staticTheme;
    private final Set<String> tokenReceivers;
    private final Set<String> imports;
    private final Set<String> declaredTypes;
    // The types imported by name, keyed by simple name.
    private final Map<String, String> namedImports = new HashMap<>();

    private TokenScanner(String name, CompilationUnitTree unit, Trees trees, List<String> errors) {
      this.name = name;
      this.unit = unit;
      this.trees = trees;
      this.errors = errors;
      awtColor =
          unit.getImports().stream()
              .map(i -> i.getQualifiedIdentifier().toString())
              .anyMatch(i -> i.equals("java.awt.Color") || i.equals("java.awt.*"));
      staticTheme =
          unit.getImports().stream()
              .anyMatch(i ->
                  i.isStatic()
                      && i.getQualifiedIdentifier()
                          .toString()
                          .startsWith(THEME_PACKAGE + "StudioTheme."));
      tokenReceivers = tokenReceivers(unit);
      imports =
          unit.getImports().stream()
              .map(i -> i.getQualifiedIdentifier().toString())
              .collect(Collectors.toSet());
      declaredTypes = declaredTypes(unit);
      for (var imported : imports)
        namedImports.put(imported.substring(imported.lastIndexOf('.') + 1), imported);
    }

    @Override
    public Void visitNewClass(NewClassTree node, Void unused) {
      String type = node.getIdentifier().toString();
      if ((type.equals("java.awt.Color") || awtColor && type.equals("Color"))
          && node.getArguments().stream().anyMatch(arg -> arg instanceof LiteralTree))
        error(node, "literal color: use a color token");
      for (var record : RECORDS)
        if (record.arguments() == node.getArguments().size() && names(type, record))
          recordTokens(node, record);
      return super.visitNewClass(node, unused);
    }

    private boolean names(String type, TokenRecord record) {
      String owner = API + record.owner();
      String qualified = owner + "." + record.name();
      if (type.equals(qualified)) return true;
      if (type.equals(record.owner() + "." + record.name()))
        return resolves(record.owner(), owner, API + "*");
      if (!type.equals(record.name())) return false;
      // An inherited member type hides an import.
      if (record.name().equals("Band") && !declaredTypes.contains("Band") && inProfileSource())
        return true;
      return resolves(record.name(), qualified, owner + ".*");
    }

    // Java takes what a unit declares or imports by name before anything a wildcard brings.
    private boolean resolves(String simple, String qualified, String wildcard) {
      if (declaredTypes.contains(simple)) return false;
      var named = namedImports.get(simple);
      return named == null ? imports.contains(wildcard) : named.equals(qualified);
    }

    // A type that implements ProfileSource, named or anonymous, has its member records by name.
    private boolean inProfileSource() {
      for (var tree : getCurrentPath()) {
        if (tree instanceof ClassTree type
            && type.getImplementsClause().stream().anyMatch(this::namesProfileSource)) return true;
        if (tree instanceof NewClassTree made
            && made.getClassBody() != null
            && namesProfileSource(made.getIdentifier())) return true;
      }
      return false;
    }

    private boolean namesProfileSource(Tree type) {
      var written = type.toString();
      if (written.equals(API + "ProfileSource")) return true;
      return written.equals("ProfileSource")
          && resolves("ProfileSource", API + "ProfileSource", API + "*");
    }

    private void recordTokens(NewClassTree node, TokenRecord record) {
      var arguments = node.getArguments();
      for (int i = 0; i < arguments.size(); i++) {
        var kind = record.tokens().get(i);
        if (kind == null
            || !(arguments.get(i) instanceof LiteralTree literal)
            || !(literal.getValue() instanceof String token)) continue;
        // An empty band color asks for the chart's own palette.
        if (token.isEmpty() && record.name().equals("Band")) continue;
        String problem = kind.problem(token);
        if (problem != null) error(node, problem);
      }
    }

    @Override
    public Void visitMethodInvocation(MethodInvocationTree node, Void unused) {
      String method = methodName(node.getMethodSelect().toString());
      var arguments = node.getArguments();
      if (!arguments.isEmpty()) {
        if (isColorDecode(method) && arguments.getFirst() instanceof LiteralTree)
          error(node, "literal color: use a color token");
        if (arguments.getLast() instanceof LiteralTree literal) {
          String problem = tokenProblem(tokenHelper(method), literal.getValue());
          if (problem != null) error(node, problem);
        }
      }
      return super.visitMethodInvocation(node, unused);
    }

    private String methodName(String method) {
      if (method.startsWith(THEME_PACKAGE + "StudioTheme."))
        return method.substring(THEME_PACKAGE.length());
      if (staticTheme && !method.contains(".")) return "StudioTheme." + method;
      return method;
    }

    private boolean isColorDecode(String method) {
      return method.equals("java.awt.Color.decode") || awtColor && method.equals("Color.decode");
    }

    private String tokenHelper(String method) {
      int dot = method.lastIndexOf('.');
      if (dot < 0) return method;
      String receiver = method.substring(0, dot);
      if (tokenReceivers.contains(receiver) || receiver.endsWith(".tokens()"))
        return "Tokens." + method.substring(dot + 1);
      return method;
    }

    private void error(Tree tree, String message) {
      long position = trees.getSourcePositions().getStartPosition(unit, tree);
      errors.add(name + ":" + unit.getLineMap().getLineNumber(position) + ": " + message);
    }
  }

  private static @Nullable String tokenProblem(String helper, Object value) {
    if (value instanceof Number) {
      return switch (helper) {
        case "StudioTheme.px", "Tokens.size" -> "literal pixel size: use a token";
        case "StudioTheme.ui", "StudioTheme.mono", "Tokens.type" ->
            "literal font size: use a token";
        default -> null;
      };
    }
    if (!(value instanceof String token)) return null;
    var kind =
        switch (helper) {
          case "StudioTheme.px", "Tokens.size" -> TokenKind.PIXEL;
          case "StudioTheme.font", "Tokens.type" -> TokenKind.TYPE;
          case "StudioTheme.color",
              "StudioTheme.hex",
              "StudioTheme.fg",
              "StudioTheme.bg",
              "Tokens.color" ->
              TokenKind.COLOR;
          default -> null;
        };
    return kind == null ? null : kind.problem(token);
  }

  private enum TokenKind {
    PIXEL("pixel", CATALOG::size),
    TYPE("type", CATALOG::type),
    COLOR("color", CATALOG::color);

    private final String name;
    private final Consumer<String> lookup;

    TokenKind(String name, Consumer<String> lookup) {
      this.name = name;
      this.lookup = lookup;
    }

    @Nullable String problem(String token) {
      try {
        lookup.accept(token);
        return null;
      } catch (IllegalArgumentException | NullPointerException failure) {
        return "unknown " + name + " token: " + token;
      }
    }
  }
}
