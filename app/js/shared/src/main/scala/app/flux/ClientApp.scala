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

  def main(): Unit = {
    console.log("  Application starting")

    setUpWakeLock()

    val apiModule = new app.api.Module
    implicit val scalaJsApiClient = apiModule.scalaJsApiClient

    loadInitialDataAndMount()
  }

  private def loadInitialDataAndMount()(implicit scalaJsApiClient: app.api.ScalaJsApiClient): Unit = {
    renderLoading()
    logFailure(scalaJsApiClient.getInitialData()).onComplete {
      case scala.util.Success(initialDataResponse) =>
        logExceptions {
          implicit val initialData = initialDataResponse
          implicit val globalModule = new ClientAppModule()

          setUpGamepad()

          // tell React to render the router in the document body
          globalModule.router().renderIntoDOM(dom.document.getElementById("root"))
        }
      case scala.util.Failure(_) =>
        renderStartupError(() => loadInitialDataAndMount())
    }
  }

  private def renderLoading(): Unit = logExceptions {
    val root = dom.document.getElementById("root")
    if (root != null) {
      root.innerHTML = """<div class="loading"><div class="loading-message">Loading....</div></div>"""
    }
  }

  private def renderStartupError(onRetry: () => Unit): Unit = logExceptions {
    val root = dom.document.getElementById("root")
    if (root != null) {
      root.innerHTML = ""
      val container = dom.document.createElement("div")
      container.setAttribute("class", "loading")
      container.setAttribute("style", "padding: 40px 20px;")

      val alert = dom.document.createElement("div")
      alert.setAttribute("class", "alert alert-danger")
      alert.setAttribute("style", "max-width: 420px; margin: 0 auto 20px auto; font-size: 16px;")
      alert.textContent = "Could not connect to the quiz server. Please check your connection and try again."

      val retryButton = dom.document.createElement("button")
      retryButton.setAttribute("type", "button")
      retryButton.setAttribute("class", "btn btn-primary btn-lg")
      retryButton.textContent = "Retry"
      retryButton.addEventListener("click", (_: Event) => onRetry())

      container.appendChild(alert)
      container.appendChild(retryButton)
      root.appendChild(container)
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
