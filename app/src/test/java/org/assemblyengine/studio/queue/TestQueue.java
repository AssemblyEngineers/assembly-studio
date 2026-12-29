package org.assemblyengine.studio.queue;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import javax.xml.stream.XMLOutputFactory;
import javax.xml.stream.XMLStreamException;
import org.junit.platform.engine.FilterResult;
import org.junit.platform.engine.TestDescriptor;
import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.engine.support.descriptor.ClassSource;
import org.junit.platform.engine.support.descriptor.MethodSource;
import org.junit.platform.launcher.Launcher;
import org.junit.platform.launcher.PostDiscoveryFilter;
import org.junit.platform.launcher.TagFilter;
import org.junit.platform.launcher.TestExecutionListener;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.TestPlan;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;

/// Runs test classes from a list that several processes share. Each takes the next class when it is
/// free, so a slow class holds up nothing else. Gradle deals classes to its processes in advance,
/// which leaves most of them idle while the unluckiest finishes.
///
/// Each class gets the result file that Gradle's own test task would write.
public final class TestQueue {
  private TestQueue() {}

  /// @param args the file that lists the classes, the file that counts those taken, and the folder
  ///   for the result files
  public static void main(String[] args) {
    // A thread that a test left behind must not keep the process, however the classes end.
    try {
      runAll(args);
      System.exit(0);
    } catch (Throwable failure) {
      failure.printStackTrace();
      System.exit(1);
    }
  }

  private static void runAll(String[] args) throws Exception {
    var classes = Files.readAllLines(Path.of(args[0]));
    var taken = Path.of(args[1]);
    var results = Files.createDirectories(Path.of(args[2]));
    var launcher = LauncherFactory.create();
    for (int next; (next = take(taken)) < classes.size(); )
      run(launcher, classes.get(next), results);
  }

  /// Takes the next number. The lock on the file makes sure no two processes take the same one.
  static int take(Path counter) throws IOException {
    try (var channel =
        FileChannel.open(
            counter,
            StandardOpenOption.CREATE,
            StandardOpenOption.READ,
            StandardOpenOption.WRITE)) {
      // Closing the channel lets the lock go.
      channel.lock();
      var held = ByteBuffer.allocate(Integer.BYTES);
      int next = channel.read(held, 0) == Integer.BYTES ? held.getInt(0) : 0;
      channel.write(ByteBuffer.allocate(Integer.BYTES).putInt(0, next + 1), 0);
      return next;
    }
  }

  static void run(Launcher launcher, String name, Path results) throws Exception {
    var request =
        LauncherDiscoveryRequestBuilder.request()
            .selectors(DiscoverySelectors.selectClass(name))
            .filters(TagFilter.excludeTags("bench"), (PostDiscoveryFilter) TestQueue::wanted)
            .build();
    var report = new Report(name);
    launcher.execute(request, report);
    // Also for a class that ran nothing: a class without a file is one that did not finish.
    report.write(results.resolve("TEST-" + name + ".xml"));
  }

  /// Leaves out what `studio.queue.without` names, each as `*Class` or `*Class.method`. A `*` at
  /// the end takes every name that goes on from there, as in Gradle's filter.
  private static FilterResult wanted(TestDescriptor test) {
    if (!(test.getSource().orElse(null) instanceof MethodSource method))
      return FilterResult.included("not a method");
    var type = method.getClassName();
    var name = type + "." + method.getMethodName();
    for (var pattern : System.getProperty("studio.queue.without", "").split(",")) {
      var part = pattern.replaceAll("^\\*|\\*$", "");
      if (part.isEmpty()) continue;
      boolean named =
          pattern.endsWith("*") ? name.contains(part) : type.endsWith(part) || name.endsWith(part);
      if (named) return FilterResult.excluded(pattern);
    }
    return FilterResult.included("wanted");
  }

  private record Case(String type, String name, double seconds, String outcome, String detail) {}

  /// What one class did, in the format Gradle and the CI read.
  static final class Report implements TestExecutionListener {
    private final String name;
    private final Instant started = Instant.now();
    private final Map<String, Long> starts = new HashMap<>();
    private TestPlan plan;
    final List<Case> cases = new ArrayList<>();

    Report(String name) {
      this.name = name;
    }

    @Override
    public synchronized void testPlanExecutionStarted(TestPlan started) {
      plan = started;
    }

    @Override
    public synchronized void executionStarted(TestIdentifier test) {
      starts.put(test.getUniqueId(), System.nanoTime());
    }

    @Override
    public synchronized void executionSkipped(TestIdentifier test, String reason) {
      skip(test, reason);
    }

    /// Counts each test that a skipped class or method holds, as Gradle does.
    private void skip(TestIdentifier test, String reason) {
      var inside = plan.getChildren(test);
      if (inside.isEmpty()) add(test, "skipped", reason);
      for (var child : inside) if (!starts.containsKey(child.getUniqueId())) skip(child, reason);
    }

    @Override
    public synchronized void executionFinished(TestIdentifier test, TestExecutionResult result) {
      var status = result.getStatus();
      if (!test.isTest() && status == TestExecutionResult.Status.ABORTED) {
        skip(test, result.getThrowable().map(TestQueue::trace).orElse(""));
        return;
      }
      // A class or a parameterized method can fail outside any one test, such as in its cleanup.
      if (!test.isTest() && status != TestExecutionResult.Status.FAILED) return;
      add(
          test,
          switch (status) {
            case SUCCESSFUL -> null;
            case ABORTED -> "skipped";
            case FAILED -> "failure";
          },
          result.getThrowable().map(TestQueue::trace).orElse(""));
    }

    private void add(TestIdentifier test, String outcome, String detail) {
      long start = starts.getOrDefault(test.getUniqueId(), System.nanoTime());
      var source = test.getSource();
      cases.add(
          new Case(
              type(source).orElse(name),
              test.getDisplayName().startsWith("[") && source.orElse(null) instanceof MethodSource m
                  ? m.getMethodName() + test.getDisplayName()
                  : test.getDisplayName(),
              (System.nanoTime() - start) / 1e9,
              outcome,
              detail));
    }

    private static Optional<String> type(Optional<? extends Object> source) {
      return source.map(at ->
          switch (at) {
            case MethodSource method -> method.getClassName();
            case ClassSource type -> type.getClassName();
            default -> null;
          });
    }

    void write(Path file) throws IOException, XMLStreamException {
      try (var out = Files.newBufferedWriter(file)) {
        var xml = XMLOutputFactory.newInstance().createXMLStreamWriter(out);
        xml.writeStartDocument("UTF-8", "1.0");
        xml.writeStartElement("testsuite");
        xml.writeAttribute("name", name);
        xml.writeAttribute("tests", Integer.toString(cases.size()));
        xml.writeAttribute("skipped", count("skipped"));
        xml.writeAttribute("failures", count("failure"));
        xml.writeAttribute("errors", "0");
        xml.writeAttribute("timestamp", started.toString());
        xml.writeAttribute(
            "time", seconds((System.currentTimeMillis() - started.toEpochMilli()) / 1000.0));
        for (var test : cases) {
          xml.writeStartElement("testcase");
          xml.writeAttribute("name", allowed(test.name()));
          xml.writeAttribute("classname", test.type());
          xml.writeAttribute("time", seconds(test.seconds()));
          if (test.outcome() != null) {
            xml.writeStartElement(test.outcome());
            xml.writeAttribute("message", allowed(test.detail().lines().findFirst().orElse("")));
            xml.writeCharacters(allowed(test.detail()));
            xml.writeEndElement();
          }
          xml.writeEndElement();
        }
        xml.writeEndElement();
        xml.writeEndDocument();
        xml.close();
      }
    }

    private String count(String outcome) {
      return Long.toString(cases.stream().filter(test -> outcome.equals(test.outcome())).count());
    }

    private static String seconds(double time) {
      return String.format(java.util.Locale.ROOT, "%.3f", time);
    }
  }

  private static String trace(Throwable failure) {
    var text = new StringWriter();
    failure.printStackTrace(new PrintWriter(text, true));
    return text.toString();
  }

  /// XML has no way to write most control characters, which a message can quote from a screen.
  static String allowed(String text) {
    var bytes = text.getBytes(StandardCharsets.UTF_8);
    return new String(bytes, StandardCharsets.UTF_8)
        .replaceAll("[^\\t\\n\\r\\x20-\\uD7FF\\uE000-\\uFFFD\\x{10000}-\\x{10FFFF}]", "?");
  }
}
