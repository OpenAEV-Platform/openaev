package io.openaev.executors.mde.service;

import com.google.common.annotations.VisibleForTesting;
import io.openaev.executors.edr.EdrDevice;
import io.openaev.executors.mde.client.MdeExecutorClient;
import io.openaev.executors.mde.config.MdeExecutorConfig;
import io.openaev.executors.mde.model.MdeDevice;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;

/**
 * Tells whether an MDE device is active: the inventory lastSeen lags by up to a day, so the recent
 * activity from Advanced Hunting decides. {@code lastActivityByDeviceId} is null when Advanced
 * Hunting is not allowed (missing AdvancedQuery.Read.All).
 */
record MdeRecentActivity(Map<String, Instant> lastActivityByDeviceId, int toleranceMinutes) {

  // Up to 45 min between two signals of an idle device, up to 15 min of Advanced Hunting delay,
  // plus 10 min of margin.
  @VisibleForTesting static final int ACTIVITY_SIGNAL_SLACK_MINUTES = 70;

  // -- READ --

  // Looks back twice the tolerance, so the activity time decides, not the window.
  static MdeRecentActivity read(MdeExecutorClient client, Integer registerIntervalSeconds) {
    int toleranceMinutes = toleranceMinutes(registerIntervalSeconds);
    return new MdeRecentActivity(
        client.getRecentDeviceActivity(2 * toleranceMinutes), toleranceMinutes);
  }

  // Activity younger than this counts as seen now. Read once per sync, so it covers a whole sync
  // interval too: 90 min with the default 20 min interval.
  @VisibleForTesting
  static int toleranceMinutes(Integer registerIntervalSeconds) {
    long seconds =
        registerIntervalSeconds != null && registerIntervalSeconds > 0
            ? registerIntervalSeconds
            : MdeExecutorConfig.DEFAULT_API_REGISTER_INTERVAL;
    return ACTIVITY_SIGNAL_SLACK_MINUTES + (int) Math.ceil(seconds / 60.0);
  }

  // -- LAST SEEN --

  // Without Advanced Hunting, the sensor health stands in for the activity.
  Instant lastSeen(MdeDevice device) {
    if (lastActivityByDeviceId != null) {
      Instant lastActivity = lastActivityByDeviceId.get(device.getId());
      if (lastActivity == null) {
        // No recent activity: the old inventory date shows it as inactive.
        return EdrDevice.parseLastSeen(device.getLastSeen());
      }
      Instant now = Instant.now();
      return lastActivity.isAfter(now.minus(toleranceMinutes, ChronoUnit.MINUTES))
          ? now
          : lastActivity;
    }
    return "Active".equalsIgnoreCase(device.getHealthStatus())
        ? Instant.now()
        : EdrDevice.parseLastSeen(device.getLastSeen());
  }
}
