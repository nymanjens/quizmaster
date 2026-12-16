package hydro.common.time

import org.junit.runner._
import org.specs2.mutable._
import org.specs2.runner._

@RunWith(classOf[JUnitRunner])
class ClockOffsetCalibratorTest extends Specification {

  "ClockOffsetCalibrator" should {
    "start uncalibrated with zero offset" in {
      val calibrator = new ClockOffsetCalibrator()
      calibrator.hasCalibration mustEqual false
      calibrator.offsetMillis mustEqual 0L
    }

    "immediately snap to the first sample even for large clock skew" in {
      val calibrator = new ClockOffsetCalibrator()
      calibrator.recordSample(serverTimeEpochMillis = 1000000L, localTimeEpochMillis = 700000L)
      calibrator.hasCalibration mustEqual true
      calibrator.offsetMillis mustEqual 300000L
    }

    "smooth small subsequent jitter samples using EMA" in {
      val calibrator = new ClockOffsetCalibrator(smoothingFactor = 0.2, largeJumpThresholdMillis = 2000L)
      calibrator.recordSample(serverTimeEpochMillis = 10000L, localTimeEpochMillis = 9000L)
      calibrator.offsetMillis mustEqual 1000L

      // Subsequent sample shifted by +100ms due to transient latency jitter -> 0.8*1000 + 0.2*1100 = 1020
      calibrator.recordSample(serverTimeEpochMillis = 12100L, localTimeEpochMillis = 11000L)
      calibrator.offsetMillis mustEqual 1020L
    }

    "immediately snap if device clock jumps beyond threshold" in {
      val calibrator = new ClockOffsetCalibrator(smoothingFactor = 0.2, largeJumpThresholdMillis = 2000L)
      calibrator.recordSample(serverTimeEpochMillis = 10000L, localTimeEpochMillis = 10000L)
      calibrator.offsetMillis mustEqual 0L

      // Device clock jumps backwards by 60 seconds
      calibrator.recordSample(serverTimeEpochMillis = 70000L, localTimeEpochMillis = 10000L)
      calibrator.offsetMillis mustEqual 60000L
    }
  }
}
