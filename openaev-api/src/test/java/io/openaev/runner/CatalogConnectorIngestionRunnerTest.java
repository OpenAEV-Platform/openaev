package io.openaev.runner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.openaev.service.catalog_connectors.CatalogConnectorIngestionService;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;
import org.springframework.boot.CommandLineRunner;

class CatalogConnectorIngestionRunnerTest {

  private static final String CATALOG = "catalog/catalog-integrators.json";

  @TempDir Path catalogDir;

  private final CatalogConnectorIngestionService ingestionService =
      mock(CatalogConnectorIngestionService.class);

  /**
   * The runner reads a fixed classpath resource: it is loaded in its own class loader, which serves
   * the given catalog content in place of the shipped one, without changing it for other tests.
   */
  private CommandLineRunner runnerReading(String catalogContent) throws Exception {
    Path catalog = catalogDir.resolve(CATALOG);
    Files.createDirectories(catalog.getParent());
    Files.writeString(catalog, catalogContent);
    ClassLoader loader =
        new CatalogClassLoader(getClass().getClassLoader(), catalog.toUri().toURL());
    return (CommandLineRunner)
        loader
            .loadClass(CatalogConnectorIngestionRunner.class.getName())
            .getConstructor(CatalogConnectorIngestionService.class)
            .newInstance(ingestionService);
  }

  private static final class CatalogClassLoader extends ClassLoader {

    private final URL catalog;

    CatalogClassLoader(ClassLoader parent, URL catalog) {
      super(parent);
      this.catalog = catalog;
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
      if (!name.equals(CatalogConnectorIngestionRunner.class.getName())) {
        return super.loadClass(name, resolve);
      }
      synchronized (getClassLoadingLock(name)) {
        Class<?> loaded = findLoadedClass(name);
        if (loaded == null) {
          String file = name.replace('.', '/') + ".class";
          try (InputStream bytes = getParent().getResourceAsStream(file)) {
            byte[] code = bytes.readAllBytes();
            loaded = defineClass(name, code, 0, code.length);
          } catch (IOException e) {
            throw new UncheckedIOException(e);
          }
        }
        return loaded;
      }
    }

    @Override
    public URL getResource(String name) {
      return CATALOG.equals(name) ? catalog : super.getResource(name);
    }
  }

  @Nested
  @DisplayName("JSON read from the catalog (RFC-OAEV-0002)")
  class JsonExchange {

    @Test
    @Tag("rfc_oaev_0002_tst_011")
    @DisplayName("Logs the error and goes on without ingesting when the catalog is not JSON")
    void given_malformedCatalog_should_logAndSkipIngestion() throws Exception {
      // Arrange
      CommandLineRunner runner = runnerReading("not json {");
      Logger runnerLogger = (Logger) LoggerFactory.getLogger(CatalogConnectorIngestionRunner.class);
      ListAppender<ILoggingEvent> logs = new ListAppender<>();
      logs.start();
      runnerLogger.addAppender(logs);
      try {
        // Act
        assertThatCode(runner::run).doesNotThrowAnyException();

        // Assert
        verify(ingestionService, never()).extractCatalog(any());
        assertThat(logs.list)
            .filteredOn(event -> event.getLevel() == Level.ERROR)
            .extracting(ILoggingEvent::getMessage)
            .containsExactly("Error while reading file : {}");
      } finally {
        runnerLogger.detachAppender(logs);
        logs.stop();
      }
    }
  }
}
