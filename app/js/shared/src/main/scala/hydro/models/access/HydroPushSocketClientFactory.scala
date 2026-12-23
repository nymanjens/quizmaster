package hydro.models.access

import java.nio.ByteBuffer

import app.AppVersion
import app.api.Picklers._
import app.api.ScalaJsApi.HydroPushSocketPacket
import app.api.ScalaJsApi.HydroPushSocketPacket.StateSnapshot
import boopickle.Default._
import hydro.common.JsLoggingUtils.logExceptions
import hydro.common.JsLoggingUtils.logFailure
import hydro.common.Listenable
import hydro.common.Listenable.WritableListenable
import hydro.common.SerializingTaskQueue
import hydro.common.time.Clock
import hydro.common.time.JsClock
import hydro.common.websocket.WebsocketClient
import org.scalajs.dom
import org.scalajs.dom.raw.Event

import scala.collection.mutable
import scala.concurrent.Future
import scala.concurrent.duration._
import scala.scalajs.concurrent.JSExecutionContext.Implicits.queue
import scala.scalajs.js

final class HydroPushSocketClientFactory(implicit clock: Clock) {

  private val _pushClientsAreOnline: WritableListenable[Boolean] = WritableListenable(true)
  private val clients: mutable.Buffer[HydroPushSocketClient] = mutable.Buffer()

  private[access] def createClient(
      name: String,
      onSnapshotReceived: StateSnapshot => Future[Unit],
  ): HydroPushSocketClient = {
    val client = new HydroPushSocketClient(name, onSnapshotReceived)
    clients += client
    client
  }

  /** Returns true if a push client socket is open or if there is no reason to believe it wouldn't be able to open. */
  def pushClientsAreOnline: Listenable[Boolean] = _pushClientsAreOnline

  /** Immediately tears down and re-establishes all push sockets. */
  def reconnectNow(): Unit = {
    for (client <- clients) {
      client.reconnectNow()
    }
  }

  private[access] final class HydroPushSocketClient private[HydroPushSocketClientFactory] (
      name: String,
      onSnapshotReceived: StateSnapshot => Future[Unit],
  ) {

    private val connectTimeoutMs: Double = 6000.0
    private val heartbeatTimeoutMs: Double = 8000.0
    private val wakeReconnectGraceMs: Double = 2000.0
    private val wakeStalenessThresholdMs: Double = 4000.0
    private val backwardClockJumpToleranceMs: Double = -2000.0

    private var lastStartToOpenMs: Double = js.Date.now()
    private var lastPacketTimeMs: Double = js.Date.now()
    private var consecutiveFailures: Int = 0

    private var activeSocket: Option[WebsocketClient[ByteBuffer]] = None
    private var reconnectTimer: Option[js.timers.SetTimeoutHandle] = None
    private val packetQueue: SerializingTaskQueue = SerializingTaskQueue.create()

    openNewSocket()
    registerLifecycleListeners()
    startWatchdog()

    def reconnectNow(): Unit = {
      consecutiveFailures = 0
      openNewSocket()
    }

    private def registerLifecycleListeners(): Unit = {
      val visibilityListener: js.Function1[Event, Unit] = _ =>
        logExceptions {
          val visibilityState = dom.document.asInstanceOf[js.Dynamic].visibilityState
          if (!js.isUndefined(visibilityState) && visibilityState.asInstanceOf[String] == "visible") {
            probeConnectionOnWake("visibilitychange")
          }
        }
      dom.document.addEventListener("visibilitychange", visibilityListener)
      dom.window.addEventListener("pageshow", (_: Event) => logExceptions(probeConnectionOnWake("pageshow")))
      dom.window.addEventListener("online", (_: Event) => logExceptions(probeConnectionOnWake("online")))
      dom.window.addEventListener("focus", (_: Event) => logExceptions(probeConnectionOnWake("focus")))
      dom.window.addEventListener(
        "offline",
        (_: Event) =>
          logExceptions {
            _pushClientsAreOnline.set(false)
          },
      )
    }

    private def probeConnectionOnWake(reason: String): Unit = {
      activeSocket match {
        case None =>
          println(s"  [$name] Wake event ($reason) while disconnected. Reconnecting immediately.")
          reconnectNow()
        case Some(ws) if !ws.isOpen && isStale(lastStartToOpenMs, wakeReconnectGraceMs) =>
          println(s"  [$name] Wake event ($reason) while socket stuck connecting. Restarting connection.")
          reconnectNow()
        case Some(ws)
            if ws.isOpen &&
              isStale(lastPacketTimeMs, wakeStalenessThresholdMs) &&
              isStale(lastStartToOpenMs, wakeStalenessThresholdMs) =>
          println(s"  [$name] Wake event ($reason) with stale connection. Restarting connection.")
          reconnectNow()
        case Some(_) =>
        // Connection is already freshly connecting or open with recent activity
      }
    }

    private def openNewSocket(): Unit = {
      cancelScheduledReconnect()
      closeActiveSocket()
      lastStartToOpenMs = js.Date.now()
      activeSocket = Some(
        WebsocketClient.open[ByteBuffer](
          name = name,
          websocketPath = "websocket/hydropush/",
          onOpen = () => {
            consecutiveFailures = 0
            lastPacketTimeMs = js.Date.now()
            _pushClientsAreOnline.set(true)
          },
          onMessageReceived = bytes => {
            lastPacketTimeMs = js.Date.now()
            consecutiveFailures = 0
            _pushClientsAreOnline.set(true)

            val packet = Unpickle[HydroPushSocketPacket].fromBytes(bytes)
            packet match {
              case snapshot: StateSnapshot =>
                updateClockFromServer(snapshot.serverTimeEpochMillis)
                logFailure(packetQueue.schedule(onSnapshotReceived(snapshot)))
              case HydroPushSocketPacket.Heartbeat(serverTimeEpochMillis) =>
                updateClockFromServer(serverTimeEpochMillis)
              case HydroPushSocketPacket.VersionCheck(versionString) =>
                if (versionString != AppVersion.versionString) {
                  println("  Detected that client version is outdated. Will reload page...")
                  dom.window.location.reload( /* forcedReload = */ true)
                }
            }
          },
          onError = () => handleDisconnect(),
          onClose = () => handleDisconnect(),
        )
      )
    }

    private def updateClockFromServer(serverTimeEpochMillis: Long): Unit = {
      clock match {
        case jsClock: JsClock => jsClock.updateServerTime(serverTimeEpochMillis)
        case _                =>
      }
    }

    private def handleDisconnect(): Unit = {
      closeActiveSocket()
      _pushClientsAreOnline.set(false)
      scheduleReconnectWithBackoff()
    }

    private def closeActiveSocket(): Unit = {
      activeSocket.foreach { ws =>
        activeSocket = None
        ws.close()
      }
    }

    private def cancelScheduledReconnect(): Unit = {
      reconnectTimer.foreach { handle =>
        reconnectTimer = None
        js.timers.clearTimeout(handle)
      }
    }

    private def scheduleReconnectWithBackoff(): Unit = {
      if (activeSocket.isEmpty && reconnectTimer.isEmpty) {
        val baseDelayMs = math.min(500 * (1 << math.min(consecutiveFailures, 4)), 5000)
        val jitterMs = (js.Math.random() * 300).toInt
        val delayMs = baseDelayMs + jitterMs
        consecutiveFailures += 1

        reconnectTimer = Some(
          js.timers.setTimeout(delayMs.milliseconds) {
            logExceptions {
              reconnectTimer = None
              if (activeSocket.isEmpty) {
                openNewSocket()
              }
            }
          }
        )
      }
    }

    private def isStale(sinceMs: Double, thresholdMs: Double): Boolean = {
      val elapsed = js.Date.now() - sinceMs
      elapsed > thresholdMs || elapsed < backwardClockJumpToleranceMs
    }

    /**
     * Periodically checks that the WebSocket isn't stuck CONNECTING and receives regular heartbeats.
     * If stalled, tears down the socket and schedules a reconnect.
     */
    private def startWatchdog(): Unit = {
      js.timers.setInterval(1.second) {
        logExceptions {
          activeSocket match {
            case Some(ws) if !ws.isOpen =>
              if (isStale(lastStartToOpenMs, connectTimeoutMs)) {
                println(s"  [$name] WebSocket stuck connecting for >6s. Closing and restarting connection")
                handleDisconnect()
              }
            case Some(_) =>
              if (
                isStale(lastPacketTimeMs, heartbeatTimeoutMs) &&
                isStale(lastStartToOpenMs, heartbeatTimeoutMs)
              ) {
                println(
                  s"  [$name] WebSocket didn't receive heartbeat for >8s. Closing and restarting connection"
                )
                handleDisconnect()
              }
            case None =>
              if (reconnectTimer.isEmpty) {
                scheduleReconnectWithBackoff()
              }
          }
        }
      }
    }
  }
}
