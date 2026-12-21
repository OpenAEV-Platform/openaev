package io.openaev.api.xtmone;

import io.openaev.xtmone.XtmOneClient.StreamConsumer;
import jakarta.servlet.http.HttpServletResponse;
import java.io.OutputStream;

/** Relays an upstream XTM One SSE stream to the servlet response as it arrives. */
final class SseRelay {

  private static final int BUFFER_SIZE = 4096;

  private SseRelay() {}

  /** Copies the stream chunk by chunk, flushing the response after each chunk. */
  static StreamConsumer to(OutputStream outputStream, HttpServletResponse response) {
    return sseStream -> {
      byte[] buf = new byte[BUFFER_SIZE];
      int n;
      while ((n = sseStream.read(buf)) != -1) {
        outputStream.write(buf, 0, n);
        // Spring 7 makes outputStream.flush() a no-op: flush the response itself.
        response.flushBuffer();
      }
    };
  }
}
