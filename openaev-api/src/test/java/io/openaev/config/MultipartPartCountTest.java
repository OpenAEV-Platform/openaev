package io.openaev.config;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.MultipartConfigElement;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.tomcat.autoconfigure.servlet.TomcatServletWebServerAutoConfiguration;
import org.springframework.boot.web.server.servlet.context.AnnotationConfigServletWebServerApplicationContext;
import org.springframework.boot.web.servlet.ServletRegistrationBean;

/**
 * The scenarios collector sends a catalogue release in one request, one part per file, and Tomcat
 * refuses a request of more than 50 parts by default. MockMvc has no Tomcat: a real one answers
 * here.
 */
@DisplayName("The number of files a request can carry")
class MultipartPartCountTest {

  private static final String SETTING = "server.tomcat.max-part-count";
  private static final int RELEASE_FILES = 500;

  /** Answers the number of parts it receives, read as Spring reads them. */
  private static ServletRegistrationBean<HttpServlet> upload() {
    HttpServlet servlet =
        new HttpServlet() {
          @Override
          protected void doPost(HttpServletRequest request, HttpServletResponse response)
              throws ServletException, IOException {
            response.getWriter().print(request.getParts().size());
          }
        };
    ServletRegistrationBean<HttpServlet> registration =
        new ServletRegistrationBean<>(servlet, "/upload");
    registration.setMultipartConfig(new MultipartConfigElement(""));
    return registration;
  }

  /** The value the platform ships: the test resources shadow the main file on the classpath. */
  private static String configuredSetting() throws IOException {
    Properties properties = new Properties();
    try (InputStream in =
        Files.newInputStream(Path.of("src/main/resources/application.properties"))) {
      properties.load(in);
    }
    return properties.getProperty(SETTING);
  }

  private static HttpResponse<String> send(int files, String... settings) {
    StringBuilder body = new StringBuilder();
    for (int i = 0; i < files; i++) {
      body.append("--part\r\nContent-Disposition: form-data; name=\"archives\"; filename=\"")
          .append(i)
          .append(".zip\"\r\n\r\nx\r\n");
    }
    HttpRequest.BodyPublisher content = HttpRequest.BodyPublishers.ofString(body + "--part--\r\n");
    HttpResponse<?>[] answer = new HttpResponse<?>[1];
    new WebApplicationContextRunner(AnnotationConfigServletWebServerApplicationContext::new)
        .withConfiguration(AutoConfigurations.of(TomcatServletWebServerAutoConfiguration.class))
        .withBean("upload", ServletRegistrationBean.class, MultipartPartCountTest::upload)
        .withPropertyValues("server.port=0")
        .withPropertyValues(settings)
        .run(
            context -> {
              int port =
                  context
                      .getSourceApplicationContext(
                          AnnotationConfigServletWebServerApplicationContext.class)
                      .getWebServer()
                      .getPort();
              try (HttpClient client = HttpClient.newHttpClient()) {
                answer[0] =
                    client.send(
                        HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/upload"))
                            .header("Content-Type", "multipart/form-data; boundary=part")
                            .POST(content)
                            .build(),
                        HttpResponse.BodyHandlers.ofString());
              }
            });
    @SuppressWarnings("unchecked")
    HttpResponse<String> response = (HttpResponse<String>) answer[0];
    return response;
  }

  @Test
  @DisplayName("holds a catalogue release of several hundred files, with the platform's setting")
  void given_theShippedSetting_should_acceptALargeRelease() throws IOException {
    // Arrange
    String shipped = configuredSetting();
    assertThat(shipped).as("the platform ships the setting").isNotBlank();

    // Act
    HttpResponse<String> response = send(RELEASE_FILES, SETTING + "=" + shipped);

    // Assert
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.body()).isEqualTo(String.valueOf(RELEASE_FILES));
  }

  @Test
  @DisplayName("is too small with Tomcat's default: the test can tell the two apart")
  void given_tomcatsDefault_should_refuseALargeRelease() {
    // Act
    HttpResponse<String> response = send(RELEASE_FILES);

    // Assert
    assertThat(response.statusCode()).isEqualTo(413);
  }
}
