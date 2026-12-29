package org.assemblyengine.studio.extensions;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.URI;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.util.Collections;
import java.util.Map;
import org.assemblyengine.studio.api.StudioModule;
import org.jspecify.annotations.Nullable;

/// Defines classes only from one verified nested jar, never a manifest class path or jar index.
/// Bytes are read before returning to the EDT, so lazy class resolution does no filesystem I/O.
final class ModuleClassLoader extends ClassLoader implements AutoCloseable {
  private volatile Map<String, byte[]> entries;

  ModuleClassLoader(Map<String, byte[]> entries) {
    super("studio-module-" + java.util.UUID.randomUUID(), new ApiParent());
    this.entries = Map.copyOf(entries);
  }

  @Override
  protected Class<?> findClass(String name) throws ClassNotFoundException {
    byte[] bytes = entries.get(name.replace('.', '/') + ".class");
    if (bytes == null) throw new ClassNotFoundException(name);
    return defineClass(name, bytes, 0, bytes.length);
  }

  @Override
  protected @Nullable URL findResource(String name) {
    byte[] bytes = entries.get(name);
    if (bytes == null) return null;
    try {
      return URL.of(
          new URI("studio-module", null, "/" + name, null),
          new URLStreamHandler() {
            @Override
            protected URLConnection openConnection(URL url) {
              return new URLConnection(url) {
                @Override
                public void connect() {}

                @Override
                public InputStream getInputStream() {
                  return new ByteArrayInputStream(bytes);
                }
              };
            }
          });
    } catch (java.net.MalformedURLException | java.net.URISyntaxException invalid) {
      throw new IllegalArgumentException("Invalid module resource name", invalid);
    }
  }

  @Override
  protected java.util.Enumeration<URL> findResources(String name) {
    URL resource = findResource(name);
    return resource == null
        ? Collections.emptyEnumeration()
        : Collections.enumeration(java.util.List.of(resource));
  }

  @Override
  public void close() {
    entries = Map.of();
  }

  private static final class ApiParent extends ClassLoader {
    ApiParent() {
      super(ClassLoader.getPlatformClassLoader());
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
      if (name.startsWith("org.assemblyengine.studio.api.")) {
        return StudioModule.class.getClassLoader().loadClass(name);
      }
      return super.loadClass(name, resolve);
    }
  }
}
