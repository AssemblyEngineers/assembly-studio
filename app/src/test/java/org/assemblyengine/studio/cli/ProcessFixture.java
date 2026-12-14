package org.assemblyengine.studio.cli;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardWatchEventKinds;
import java.util.concurrent.CountDownLatch;

public final class ProcessFixture {
  public static void main(String[] args) throws Exception {
    switch (args[0]) {
      case "args" -> System.out.print(args[1]);
      case "streams" -> writeBothStreams();
      case "invalid" -> {
        System.out.write(255);
        System.out.flush();
      }
      case "fast" -> {
        System.out.print("out");
        System.err.print("err");
      }
      case "exit" -> System.exit(7);
      case "abrupt" -> Runtime.getRuntime().halt(9);
      case "parent-wait" -> waitWithChild(args[1], args[2]);
      case "inherit" -> exitWithInheritedStreams(args[1], args[2]);
      case "child" -> publishChildPid(Path.of(args[1]));
      case "wait" -> {
        Files.writeString(Path.of(args[1]), "ready");
        System.in.read();
        // stdin is closed by the runner, so remain alive until terminated.
        waitForTermination();
      }
      case "eof" -> {
        Files.writeString(Path.of(args[1]), "ready");
        System.in.readAllBytes();
      }
      case "lines" -> writeGatedEvents(Path.of(args[1]));
      case "stubborn" -> waitWithBlockedShutdown(Path.of(args[1]));
      default -> throw new IllegalArgumentException();
    }
  }

  private static void writeBothStreams() throws IOException, InterruptedException {
    byte[] bytes = "x".repeat(100_000).getBytes(StandardCharsets.UTF_8);
    Thread other =
        new Thread(() -> {
          try {
            System.err.write(bytes);
          } catch (Exception e) {
            throw new RuntimeException(e);
          }
        });
    other.start();
    System.out.write(bytes);
    other.join();
  }

  private static void launchChild(String pidFile, String classPath) throws IOException {
    new ProcessBuilder(
            Path.of(System.getProperty("java.home"), "bin", "java").toString(),
            "-cp",
            classPath,
            ProcessFixture.class.getName(),
            "child",
            pidFile)
        .inheritIO()
        .start();
  }

  private static void waitWithChild(String pidFile, String classPath)
      throws IOException, InterruptedException {
    launchChild(pidFile, classPath);
    awaitFile(Path.of(pidFile));
    waitForTermination();
  }

  private static void exitWithInheritedStreams(String pidFile, String classPath)
      throws IOException, InterruptedException {
    launchChild(pidFile, classPath);
    Path pid = Path.of(pidFile);
    Path parent = pid.getParent();
    try (var watch = parent.getFileSystem().newWatchService()) {
      parent.register(watch, StandardWatchEventKinds.ENTRY_CREATE);
      while (!Files.exists(pid)) watch.take().reset();
    }
    System.out.print("parent exited");
  }

  private static void publishChildPid(Path pid) throws IOException, InterruptedException {
    Path temporary = Files.createTempFile(pid.getParent(), "child-pid-", ".tmp");
    Files.writeString(temporary, Long.toString(ProcessHandle.current().pid()));
    Files.move(temporary, pid, StandardCopyOption.ATOMIC_MOVE);
    waitForTermination();
  }

  private static void awaitFile(Path gate) throws InterruptedException {
    while (!Files.exists(gate)) Thread.sleep(10);
  }

  private static void writeGatedEvents(Path gate) throws InterruptedException {
    // One event before the gate lets a test observe progress while the process is still running.
    System.out.print(
        "{\"command\":\"fetch snapshot\",\"event\":\"started\",\"server\":\"main\"}\n");
    System.out.flush();
    awaitFile(gate);
    System.out.print("not json\n");
    System.out.print("{\"done\":1,\"event\":\"progress\",\"total\":2}\n");
    System.out.print("{\"event\":\"finished\",\"path\":\"p\"}");
    System.out.flush();
  }

  private static void waitWithBlockedShutdown(Path ready) throws IOException, InterruptedException {
    // A blocked shutdown hook leaves only a forcible kill.
    Runtime.getRuntime()
        .addShutdownHook(
            new Thread(() -> {
              try {
                waitForTermination();
              } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
              }
            }));
    Files.writeString(ready, "ready");
    waitForTermination();
  }

  private static void waitForTermination() throws InterruptedException {
    new CountDownLatch(1).await();
  }
}
