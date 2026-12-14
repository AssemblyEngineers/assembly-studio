package org.assemblyengine.studio.cli;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

public final class ProcessFixture {
  public static void main(String[] args) throws Exception {
    switch (args[0]) {
      case "args" -> System.out.print(args[1]);
      case "streams" -> {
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
      case "parent-wait" -> {
        new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp",
                args[2],
                ProcessFixture.class.getName(),
                "child",
                args[1])
            .inheritIO()
            .start();
        while (!Files.exists(Path.of(args[1]))) Thread.sleep(10);
        new java.util.concurrent.CountDownLatch(1).await();
      }
      case "inherit" -> {
        new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp",
                args[2],
                ProcessFixture.class.getName(),
                "child",
                args[1])
            .inheritIO()
            .start();
        try (var watch = Path.of(args[1]).getParent().getFileSystem().newWatchService()) {
          Path.of(args[1])
              .getParent()
              .register(watch, java.nio.file.StandardWatchEventKinds.ENTRY_CREATE);
          while (!Files.exists(Path.of(args[1]))) watch.take().reset();
        }
        System.out.print("parent exited");
      }
      case "child" -> {
        Path pid = Path.of(args[1]);
        Path temporary = Files.createTempFile(pid.getParent(), "child-pid-", ".tmp");
        Files.writeString(temporary, Long.toString(ProcessHandle.current().pid()));
        Files.move(temporary, pid, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        new java.util.concurrent.CountDownLatch(1).await();
      }
      case "wait" -> {
        Files.writeString(Path.of(args[1]), "ready");
        System.in.read();
        // stdin is closed by the runner, so remain alive until terminated.
        new java.util.concurrent.CountDownLatch(1).await();
      }
      case "eof" -> {
        Files.writeString(Path.of(args[1]), "ready");
        System.in.readAllBytes();
      }
      case "lines" -> {
        // One event, then nothing until the test creates the gate file, so a test can see the
        // first line arrive while the process is certainly still running.
        System.out.print(
            "{\"command\":\"fetch snapshot\",\"event\":\"started\",\"server\":\"main\"}\n");
        System.out.flush();
        while (!Files.exists(Path.of(args[1]))) Thread.sleep(10);
        System.out.print("not json\n");
        System.out.print("{\"done\":1,\"event\":\"progress\",\"total\":2}\n");
        System.out.print("{\"event\":\"finished\",\"path\":\"p\"}");
        System.out.flush();
      }
      case "stubborn" -> {
        // A blocked shutdown hook makes the termination signal a no-op, leaving only a forcible
        // kill.
        Runtime.getRuntime()
            .addShutdownHook(
                new Thread(() -> {
                  try {
                    new java.util.concurrent.CountDownLatch(1).await();
                  } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                  }
                }));
        Files.writeString(Path.of(args[1]), "ready");
        new java.util.concurrent.CountDownLatch(1).await();
      }
      default -> throw new IllegalArgumentException();
    }
  }
}
