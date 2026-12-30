package io.openaev.api.capabilities;

import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.openaev.IntegrationTest;
import io.openaev.config.OpenAEVConfig;
import io.openaev.rest.settings.PreviewFeature;
import io.openaev.utils.mockUser.WithMockUser;
import java.time.Duration;
import java.util.concurrent.Executor;
import java.util.concurrent.ThreadPoolExecutor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.cache.CacheManager;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.test.web.servlet.MockMvc;

@WithMockUser(isAdmin = true)
@DisplayName("Capability API tests")
class CapabilityApiTest extends IntegrationTest {

  private static final String CAPABILITIES_URI = "/api/capabilities";
  private static final String MARKING_CAPABILITY = "ACCESS_MARKING_DEFINITION";

  @Autowired private MockMvc mvc;
  @Autowired private OpenAEVConfig openAEVConfig;
  @Autowired private CacheManager cacheManager;

  @Autowired
  @Qualifier("streamExecutor")
  private Executor streamExecutor;

  private String originalDevFeatures;

  @BeforeEach
  void setUp() {
    originalDevFeatures = openAEVConfig.getEnabledDevFeatures();
    openAEVConfig.setEnabledDevFeatures("");
    clearFeatureCache();
  }

  @AfterEach
  void tearDown() {
    openAEVConfig.setEnabledDevFeatures(originalDevFeatures);
    clearFeatureCache();
  }

  /**
   * Evicts the cached feature flags only once the stream listeners are idle: they read the flags on
   * a pool thread after each DB commit, and a read still in flight would store the old value after
   * the eviction.
   */
  private void clearFeatureCache() {
    ThreadPoolExecutor pool = ((ThreadPoolTaskExecutor) streamExecutor).getThreadPoolExecutor();
    await()
        .atMost(Duration.ofSeconds(30))
        .until(() -> pool.getCompletedTaskCount() == pool.getTaskCount());
    var cache = cacheManager.getCache("global");
    if (cache != null) {
      cache.clear();
    }
  }

  @Nested
  @DisplayName("Feature gates")
  class FeatureGates {

    @Test
    @DisplayName("Should hide a gated capability while its preview feature is off")
    void given_feature_off_should_hide_gated_capability() throws Exception {
      // -- ACT & ASSERT --
      mvc.perform(get(CAPABILITIES_URI))
          .andExpect(status().isOk())
          .andExpect(content().string(not(containsString(MARKING_CAPABILITY))));
    }

    @Test
    @DisplayName("Should show a gated capability as soon as its preview feature is turned on")
    void given_feature_on_should_show_gated_capability() throws Exception {
      // -- ARRANGE --
      openAEVConfig.setEnabledDevFeatures(PreviewFeature.MARKING.getValue());
      clearFeatureCache();

      // -- ACT & ASSERT --
      mvc.perform(get(CAPABILITIES_URI))
          .andExpect(status().isOk())
          .andExpect(content().string(containsString(MARKING_CAPABILITY)));
    }
  }
}
