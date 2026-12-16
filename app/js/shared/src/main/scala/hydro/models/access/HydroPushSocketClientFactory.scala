package hydro.models.access

import java.nio.ByteBuffer
import java.time.Instant

import app.api.ScalaJsApi.HydroPushSocketPacket
import app.api.ScalaJsApi.HydroPushSocketPacket.StateSnapshot
import boopickle.Default._
import app.api.Picklers._
import app.AppVersion
import hydro.common.Listenable
import hydro.common.Listenable.WritableListenable
import hydro.common.time.Clock
import hydro.common.websocket.WebsocketClient
import org.scalajs.dom
import org.scalajs.dom.raw.Event
import hydro.common.time.JavaTimeImplicits._

import scala.async.Async.async
import scala.async.Async.await
import scala.concurrent.Future
import scala.concurrent.duration._
import scala.scalajs.concurrent.JSExecutionContext.Implicits.queue
import scala.scalajs.js

final class HydroPushSocketClientFactory(implicit clock: Clock) {

  private val _pushClientsAreOnline: WritableListenable[Boolean] = WritableListenable(true)

  private[access] def createClient(
      name: String,
      onSnapshotReceived: StateSnapshot => Future[Unit],
  ): HydroPushSocketClient =
    new HydroPushSocketClient(name, onSnapshotReceived)

  /** Returns true if a push client socket is open or if there is no reason to believe it wouldn't be able to open. */
  def pushClientsAreOnline: Listenable[Boolean] = _pushClientsAreOnline

  private[access] final class HydroPushSocketClient private[HydroPushSocketClientFactory] (
      name: String,
      onSnapshotReceived: StateSnapshot => Future[Unit],
  ) {

    private var lastStartToOpenTime: Instant = clock.nowInstant
    private var lastPacketTime: Instant = clock.nowInstant

    private var websocketClient: Option[Future[WebsocketClient[ByteBuffer]]] = Some(
      openWebsocketClient()
    )

    private val onlineListener: js.Function1[Event, Unit] = _ => openWebsocketIfEmpty()

    dom.window.addEventListener("online", onlineListener)
    dom.window.addEventListener("focus", onlineListener)
    startCheckingLastPacketTimeNotTooLongAgo()

    private def openWebsocketIfEmpty() = {
      if (websocketClient.isEmpty) {
        websocketClient = Some(openWebsocketClient())
      }
    }

    private def openWebsocketClient(): Future[WebsocketClient[ByteBuffer]] = {
      lastStartToOpenTime = clock.nowInstant
      WebsocketClient.open[ByteBuffer](
        name = name,
        websocketPath = "websocket/hydropush/",
        onMessageReceived = bytes =>
          async {
            val packet = Unpickle[HydroPushSocketPacket].fromBytes(bytes)
            packet match {
              case snapshot: StateSnapshot =>
                await(onSnapshotReceived(snapshot))
              case HydroPushSocketPacket.Heartbeat(_) => // Do nothing
              case HydroPushSocketPacket.VersionCheck(versionString) =>
                if (versionString != AppVersion.versionString) {
                  println("  Detected that client version is outdated. Will reload page...")
                  dom.window.location.reload( /* forcedReload = */ true)
                }
            }
            _pushClientsAreOnline.set(true)
            lastPacketTime = clock.nowInstant
          },
        onClose = () => {
          websocketClient = None
          js.timers.setTimeout(500.milliseconds)(openWebsocketIfEmpty())
          _pushClientsAreOnline.set(false)
        },
      )
    }

    /**
     * This method checks that we get regular heartbeats. If not, it closes and re-opens the connection.
     *
     * This aims to solve a bug that sometimes the connection seems to be open while nothing actually gets received.
     */
    private def startCheckingLastPacketTimeNotTooLongAgo(): Unit = {
      val timeoutDuration = 8.seconds
      def cyclicLogic(): Unit = {
        websocketClient match {
          case Some(clientFuture)
              if clientFuture.isCompleted &&
                (clock.nowInstant - lastPacketTime) > java.time.Duration.ofSeconds(10) &&
                (clock.nowInstant - lastStartToOpenTime) > java.time.Duration.ofSeconds(10) =>
            println(
              s"  [$name] WebSocket didn't receive heartbeat for $timeoutDuration. Closing and restarting connection"
            )
            websocketClient = None
            clientFuture.value.get.get.close()

          case _ =>
        }

        openWebsocketIfEmpty()
      }

      js.timers.setInterval(100.milliseconds)(cyclicLogic())
    }
  }
}
