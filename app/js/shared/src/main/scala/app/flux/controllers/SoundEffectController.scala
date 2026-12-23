package app.flux.controllers

import scala.concurrent.duration._
import app.flux.router.AppPages
import app.flux.ClientApp.HtmlImage
import app.models.access.ModelFields
import app.models.quiz.Team
import hydro.common.JsLoggingUtils.logExceptions
import hydro.flux.action.Action
import hydro.flux.action.Dispatcher
import hydro.flux.action.StandardActions
import hydro.flux.router.Page
import hydro.jsfacades.Audio
import hydro.models.access.JsEntityAccess
import hydro.models.modification.EntityModification

import scala.collection.immutable.Seq
import scala.collection.mutable
import scala.scalajs.concurrent.JSExecutionContext.Implicits.queue
import scala.scalajs.js

final class SoundEffectController(implicit
    dispatcher: Dispatcher
) {
  private var currentPage: Page = _
  private val soundsPlaying: mutable.Set[SoundEffect] = mutable.Set()
  private val preloadedEffects: mutable.Set[SoundEffect] = mutable.Set()
  // Keep a reference to preloaded media to avoid garbage collection cleaning it up
  private val preloadedAudios: mutable.Buffer[Audio] = mutable.Buffer()

  dispatcher.registerPartialSync(dispatcherListener)

  // **************** Public API ****************//
  def playNewSubmission(): Unit = playSoundEffect(SoundEffect.NewSubmission)
  def playRevealingSubmission(correct: Boolean): Unit = {
    if (correct) {
      playSoundEffect(SoundEffect.CorrectSubmission)
    } else {
      playSoundEffect(SoundEffect.IncorrectSubmission)
    }
  }
  def playTimerRunsOut(): Unit = playSoundEffect(SoundEffect.TimerRunsOut)
  def playScoreIncreased(): Unit = playSoundEffect(SoundEffect.ScoreIncreased)

  def timerAlmostRunningOutDetails: SoundDetails = SoundDetails(
    filepath = SoundEffect.TimerAlmostRunningOut.filepath,
    duration = java.time.Duration.ofSeconds(12).plusMillis(720),
    canPlayOnCurrentPage = canPlaySoundEffectsOnThisPage(SoundEffect.TimerAlmostRunningOut),
  )

  // **************** Public types ****************//
  case class SoundDetails(
      filepath: String,
      duration: java.time.Duration,
      canPlayOnCurrentPage: Boolean,
  )

  // **************** Private helper methods ****************//
  private def dispatcherListener: PartialFunction[Action, Unit] = {
    case StandardActions.SetPageLoadingState( /* isLoading = */ _, currentPage) =>
      this.currentPage = currentPage
      preloadMediaForCurrentPage()
  }

  private def canPlaySoundEffectsOnThisPage(soundEffect: SoundEffect): Boolean = {
    currentPage match {
      case AppPages.Quiz => true
      case _: AppPages.TeamController =>
        soundEffect match {
          case SoundEffect.NewSubmission       => true
          case SoundEffect.CorrectSubmission   => true
          case SoundEffect.IncorrectSubmission => true
          case _                               => false
        }
      case _ => false
    }
  }

  private def playSoundEffect(
      soundEffect: SoundEffect,
      minTimeBetweenPlays: Option[FiniteDuration] = None,
  ): Unit = logExceptions {
    if (canPlaySoundEffectsOnThisPage(soundEffect)) {
      if (minTimeBetweenPlays.isDefined && (soundsPlaying contains soundEffect)) {
        // Skip
      } else {
        soundsPlaying.add(soundEffect)
        val audio = new Audio(soundEffect.filepath)
        audio.addEventListener(
          "ended",
          () => {
            val timeoutTime = minTimeBetweenPlays getOrElse (0.seconds)
            js.timers.setTimeout(timeoutTime)(logExceptions {
              soundsPlaying.remove(soundEffect)
            })
          },
        )

        println(s"  Playing ${soundEffect.filepath}..")
        val playPromise = audio.play()
        if (!js.isUndefined(playPromise) && playPromise != null) {
          playPromise.toFuture.failed.foreach { err =>
            println(s"  Could not play ${soundEffect.filepath}: $err")
            soundsPlaying.remove(soundEffect)
          }
        }
      }
    }
  }

  private def preloadMediaForCurrentPage(): Unit = logExceptions {
    val effectsToPreload = SoundEffect.all.filter { soundEffect =>
      canPlaySoundEffectsOnThisPage(soundEffect) && !preloadedEffects.contains(soundEffect)
    }
    if (effectsToPreload.nonEmpty) {
      println(s"  Preloading ${effectsToPreload.size} sound effect(s)...")
      for (soundEffect <- effectsToPreload) {
        preloadedEffects.add(soundEffect)
        val audio = new Audio(soundEffect.filepath)
        preloadedAudios.append(audio)
      }
    }
  }

  private sealed abstract class SoundEffect(val filepath: String)
  private object SoundEffect {
    def all: Seq[SoundEffect] =
      Seq(
        NewSubmission,
        CorrectSubmission,
        IncorrectSubmission,
        ScoreIncreased,
        TimerRunsOut,
        TimerAlmostRunningOut,
      )

    case object NewSubmission extends SoundEffect("/assets/soundeffects/new_submission.mp3")
    case object CorrectSubmission extends SoundEffect("/assets/soundeffects/correct_submission.mp3")
    case object IncorrectSubmission extends SoundEffect("/assets/soundeffects/incorrect_submission.mp3")
    case object ScoreIncreased extends SoundEffect("/assets/soundeffects/score_increased.mp3")
    case object TimerRunsOut extends SoundEffect("/assets/soundeffects/timer_runs_out.mp3")
    case object TimerAlmostRunningOut extends SoundEffect("/assets/soundeffects/timer_almost_running_out.mp3")
  }
}
