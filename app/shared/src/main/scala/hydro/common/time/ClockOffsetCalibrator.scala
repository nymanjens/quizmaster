package hydro.common.time

/**
 * Tracks a smoothed estimate of (serverEpochMillis - clientEpochMillis) so client timers stay
 * synchronized with server timestamps even when a mobile device's system clock is skewed.
 */
final class ClockOffsetCalibrator(
    smoothingFactor: Double = 0.2,
    largeJumpThresholdMillis: Long = 2000L,
) {
  private var _hasCalibration: Boolean = false
  private var _offsetMillis: Long = 0L

  def offsetMillis: Long = _offsetMillis

  def hasCalibration: Boolean = _hasCalibration

  def recordSample(serverTimeEpochMillis: Long, localTimeEpochMillis: Long): Unit = {
    val measuredOffsetMillis = serverTimeEpochMillis - localTimeEpochMillis
    if (!_hasCalibration || math.abs(measuredOffsetMillis - _offsetMillis) > largeJumpThresholdMillis) {
      _offsetMillis = measuredOffsetMillis
      _hasCalibration = true
    } else {
      _offsetMillis =
        math.round((1.0 - smoothingFactor) * _offsetMillis + smoothingFactor * measuredOffsetMillis)
    }
  }
}
