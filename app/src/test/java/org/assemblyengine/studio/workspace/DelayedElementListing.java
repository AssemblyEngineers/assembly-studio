package org.assemblyengine.studio.workspace;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/// Lets the real engine publish diagnostics while Studio is still waiting for its first listing.
final class DelayedElementListing {
  private static final String RELAY =
      """
      import json, os, pathlib, subprocess, sys, threading, time

      engine, directory, *args = sys.argv[1:]
      if args != ['serve']:
          os.execv(engine, [engine, *args])
      directory = pathlib.Path(directory)
      release = directory / 'release'
      process = subprocess.Popen([engine, *args], stdin=subprocess.PIPE, stdout=subprocess.PIPE)
      listings = set()
      held = []
      output = threading.Lock()

      def read(stream):
          headers = {}
          for line in iter(stream.readline, b''):
              if not line.strip():
                  return stream.read(int(headers[b'content-length']))
              name, value = line.split(b':', 1)
              headers[name.lower()] = value.strip()

      def write(stream, body):
          stream.write(b'Content-Length: %d\\r\\n\\r\\n' % len(body) + body)
          stream.flush()

      def replies():
          while (body := read(process.stdout)) is not None:
              reply = json.loads(body)
              with output:
                  if reply.get('id') in listings and held is not None:
                      held.append(body)
                      (directory / 'held').touch()
                  else:
                      write(sys.stdout.buffer, body)

      def release_listings():
          global held
          while not release.exists():
              time.sleep(.01)
          with output:
              for body in held:
                  write(sys.stdout.buffer, body)
              held = None

      threading.Thread(target=replies, daemon=True).start()
      threading.Thread(target=release_listings, daemon=True).start()
      try:
          while (body := read(sys.stdin.buffer)) is not None:
              request = json.loads(body)
              if request.get('method') == 'ae/elements':
                  listings.add(request['id'])
              write(process.stdin, body)
      finally:
          process.terminate()
          process.wait()
      """;

  private final Path directory;

  DelayedElementListing(Path directory) throws IOException {
    this.directory = Files.createDirectory(directory);
  }

  Path launcher(Path engine) throws IOException {
    var script = Files.writeString(directory.resolve("relay.py"), RELAY);
    var launcher =
        Files.writeString(
            directory.resolve("ae"),
            "#!/bin/sh\nexec python3 "
                + quote(script)
                + " "
                + quote(engine)
                + " "
                + quote(directory)
                + " \"$@\"\n");
    if (!launcher.toFile().setExecutable(true, true))
      throw new IOException("Can't run " + launcher);
    return launcher;
  }

  boolean holding() {
    return Files.exists(directory.resolve("held"));
  }

  void release() throws IOException {
    Files.createFile(directory.resolve("release"));
  }

  private static String quote(Path path) {
    return "'" + path.toString().replace("'", "'\"'\"'") + "'";
  }
}
