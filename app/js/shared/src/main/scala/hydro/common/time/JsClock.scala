package hydro.common.time

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime

final class JsClock extends Clock {

  private val calibrator = new ClockOffsetCalibrator()

  def updateServerTime(serverTimeEpochMillis: Long): Unit = {
    calibrator.recordSample(
      serverTimeEpochMillis = serverTimeEpochMillis,
      localTimeEpochMillis = Instant.now().toEpochMilli,
    )
  }

  override def now = {
    val date = LocalDate.now()
    val time = LocalTime.now()
    val localNow = LocalDateTime.of(date, time)
    val offsetMillis = calibrator.offsetMillis
    if (offsetMillis == 0L) localNow else localNow.plus(Duration.ofMillis(offsetMillis))
  }

  override def nowInstant = {
    Instant.ofEpochMilli(Instant.now().toEpochMilli + calibrator.offsetMillis)
  }
}
