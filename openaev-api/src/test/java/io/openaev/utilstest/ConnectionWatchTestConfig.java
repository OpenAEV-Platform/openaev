package io.openaev.utilstest;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.sql.DataSource;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.datasource.DelegatingDataSource;

/**
 * Counts, per thread, the connections the application holds open at the same time. Import it on a
 * test that asserts how many connections one request holds at once: the count is the number of
 * connections taken from the pool and not yet closed, and {@link #peakOnThisThread} is its highest
 * value since {@link #reset}. A request served by MockMvc runs on the thread of the test, so the
 * peak of that thread is the peak of the request.
 */
@TestConfiguration
public class ConnectionWatchTestConfig {

  private static final ThreadLocal<int[]> OPEN_AND_PEAK = ThreadLocal.withInitial(() -> new int[2]);

  @Bean
  static BeanPostProcessor connectionWatchDataSourceWrapper() {
    return new BeanPostProcessor() {
      @Override
      public Object postProcessAfterInitialization(Object bean, String beanName) {
        return bean instanceof DataSource dataSource ? new WatchedDataSource(dataSource) : bean;
      }
    };
  }

  /** Starts a new count on this thread. */
  public static void reset() {
    OPEN_AND_PEAK.set(new int[2]);
  }

  /** The most connections this thread held open at once since {@link #reset}. */
  public static int peakOnThisThread() {
    return OPEN_AND_PEAK.get()[1];
  }

  private static final class WatchedDataSource extends DelegatingDataSource {

    private WatchedDataSource(DataSource target) {
      super(target);
    }

    @Override
    public Connection getConnection() throws SQLException {
      return watched(super.getConnection());
    }

    @Override
    public Connection getConnection(String username, String password) throws SQLException {
      return watched(super.getConnection(username, password));
    }

    private static Connection watched(Connection connection) {
      int[] count = OPEN_AND_PEAK.get();
      count[0]++;
      count[1] = Math.max(count[1], count[0]);
      AtomicBoolean closed = new AtomicBoolean();
      InvocationHandler handler =
          (proxy, method, args) -> {
            if ("close".equals(method.getName()) && closed.compareAndSet(false, true)) {
              OPEN_AND_PEAK.get()[0]--;
            }
            try {
              return method.invoke(connection, args);
            } catch (InvocationTargetException e) {
              throw e.getCause();
            }
          };
      return (Connection)
          Proxy.newProxyInstance(
              Connection.class.getClassLoader(), new Class<?>[] {Connection.class}, handler);
    }
  }
}
