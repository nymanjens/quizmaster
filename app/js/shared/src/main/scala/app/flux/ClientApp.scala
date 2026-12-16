package app.flux

import app.models.quiz.config.QuizConfig
import app.models.quiz.config.QuizConfig.Question
import hydro.common.JsLoggingUtils.logExceptions
import hydro.common.JsLoggingUtils.logFailure
import hydro.common.MobileUtils
import hydro.jsfacades.Audio
import org.scalajs.dom
import org.scalajs.dom.console
import org.scalajs.dom.raw.Event

import scala.async.Async.async
import scala.async.Async.await
import scala.collection.mutable
import scala.scalajs.concurrent.JSExecutionContext.Implicits.queue
import scala.scalajs.js
import scala.scalajs.js.annotation.JSGlobal

object ClientApp {

  def main(): Unit = async {
    console.log("  Application starting")

    // create stylesheet
    //GlobalStyles.addToDocument()

    setUpWakeLock()

    val commonTimeModule = new hydro.common.time.Module
    implicit val clock = commonTimeModule.clock

    val apiModule = new app.api.Module
    implicit val scalaJsApiClient = apiModule.scalaJsApiClient
    implicit val initialDataResponse = await(logFailure(scalaJsApiClient.getInitialData()))

    logExceptions {
      implicit val globalModule = new ClientAppModule()

      setUpGamepad()

      // tell React to render the router in the document body
      globalModule.router().renderIntoDOM(dom.document.getElementById("root"))
    }
  }

  private def setUpWakeLock(): Unit = logExceptions {
    if (MobileUtils.isMobileOrTablet) {
      val nav = dom.window.navigator.asInstanceOf[js.Dynamic]
      if (!js.isUndefined(nav.wakeLock) && nav.wakeLock != null) {
        var currentSentinel: Option[js.Dynamic] = None
        var requestInFlight: Boolean = false

        def requestWakeLock(): Unit = logExceptions {
          val visibilityState = dom.document.asInstanceOf[js.Dynamic].visibilityState
          val isVisible = js.isUndefined(visibilityState) || visibilityState.asInstanceOf[String] == "visible"
          if (isVisible && currentSentinel.isEmpty && !requestInFlight) {
            requestInFlight = true
            val promise = nav.wakeLock.request("screen").asInstanceOf[js.Promise[js.Dynamic]]
            promise.toFuture.onComplete {
              case scala.util.Success(sentinel) =>
                requestInFlight = false
                currentSentinel = Some(sentinel)
                sentinel.addEventListener(
                  "release",
                  (_: Event) => {
                    currentSentinel = None
                  },
                )
              case scala.util.Failure(_) =>
                requestInFlight = false
            }
          }
        }

        val gestureHandler: js.Function1[Event, Unit] = _ => requestWakeLock()
        dom.document.addEventListener("click", gestureHandler)
        dom.document.addEventListener("touchstart", gestureHandler)
        dom.document.addEventListener(
          "visibilitychange",
          (_: Event) => {
            val visibilityState = dom.document.asInstanceOf[js.Dynamic].visibilityState
            if (!js.isUndefined(visibilityState) && visibilityState.asInstanceOf[String] == "visible") {
              requestWakeLock()
            }
          },
        )
        requestWakeLock()
      }
    }
  }

  @js.native
  @JSGlobal(name = "Image")
  class HtmlImage extends js.Object {
    // var src: js.Any = js.native // Doesn't compile for unknown reason
  }

  private def setUpGamepad(): Unit = {
    // This is probably superfluous, but on Mac OS X this may cause the controller API to be enabled.
    dom.window.addEventListener(
      "gamepadconnected",
      (event: Event) => {
        println("  A gamepad was connected!")
      },
    )
  }
}
