package hydro.controllers

import java.nio.ByteBuffer

import akka.stream.Materializer
import akka.stream.OverflowStrategy
import akka.stream.scaladsl._
import app.api.Picklers._
import app.api.ScalaJsApi.HydroPushSocketPacket
import app.api.ScalaJsApi.HydroPushSocketPacket.StateSnapshot
import app.api.ScalaJsApiServerFactory
import app.models.access.JvmEntityAccess
import app.AppVersion
import app.api.ScalaJsApi
import boopickle.Default._
import com.google.inject.Inject
import hydro.api.ScalaJsApiRequest
import hydro.common.time.Clock
import hydro.controllers.InternalApi.ScalaJsApiCaller
import play.api.i18n.I18nSupport
import play.api.i18n.MessagesApi
import play.api.mvc._

import scala.concurrent.ExecutionContext
import scala.concurrent.duration._

final class InternalApi @Inject() (implicit
    override val messagesApi: MessagesApi,
    components: ControllerComponents,
    clock: Clock,
    entityAccess: JvmEntityAccess,
    scalaJsApiServerFactory: ScalaJsApiServerFactory,
    playConfiguration: play.api.Configuration,
    env: play.api.Environment,
    scalaJsApiCaller: ScalaJsApiCaller,
    materializer: Materializer,
    executionContext: ExecutionContext,
) extends AbstractController(components)
    with I18nSupport {

  def scalaJsApiPost(path: String) = Action(parse.raw) { implicit request =>
    val requestBuffer: ByteBuffer = request.body.asBytes(parse.UNLIMITED).get.asByteBuffer
    val argsMap = Unpickle[Map[String, ByteBuffer]].fromBytes(requestBuffer)

    val bytes = doScalaJsApiCall(path, argsMap)
    Ok(bytes)
  }

  def scalaJsApiGet(path: String) = Action(parse.raw) { implicit request =>
    val bytes = doScalaJsApiCall(path, argsMap = Map())
    Ok(bytes)
  }

  def scalaJsApiWebsocket = WebSocket.accept[Array[Byte], Array[Byte]] { _ =>
    Flow[Array[Byte]].map { requestBytes =>
      val request = Unpickle[ScalaJsApiRequest].fromBytes(ByteBuffer.wrap(requestBytes))

      doScalaJsApiCall(request.path, request.args)
    }
  }

  def hydroPushSocketWebsocket = WebSocket.accept[Array[Byte], Array[Byte]] { _ =>
    def packetToBytes(packet: HydroPushSocketPacket): Array[Byte] = {
      val responseBuffer = Pickle.intoBytes(packet)
      val data: Array[Byte] = Array.ofDim[Byte](responseBuffer.remaining())
      responseBuffer.get(data)
      data
    }

    // Bounded queue of size 1 with dropHead: slow or sleeping mobile clients never backpressure
    // other connections and always receive the newest authoritative state snapshot.
    val (queue, liveSnapshotSource) =
      Source.queue[HydroPushSocketPacket](bufferSize = 1, OverflowStrategy.dropHead).preMaterialize()

    val listener: StateSnapshot => Unit = snapshot => {
      queue.offer(snapshot)
    }

    // Register listener BEFORE capturing initialSnapshot so no update between capture and subscribe is lost.
    entityAccess.registerSnapshotListener(listener)
    val initialSnapshot = entityAccess.currentSnapshot(submissionsChanged = true)
    val versionCheck = HydroPushSocketPacket.VersionCheck(versionString = AppVersion.versionString)

    queue.watchCompletion().onComplete { _ =>
      entityAccess.deregisterSnapshotListener(listener)
    }

    val heartbeatSource: Source[HydroPushSocketPacket, _] =
      Source.tick(2.seconds, 2.seconds, ()).map { _ =>
        HydroPushSocketPacket.Heartbeat(serverTimeEpochMillis = clock.nowInstant.toEpochMilli)
      }

    val liveSource: Source[HydroPushSocketPacket, _] =
      Source.combine(liveSnapshotSource, heartbeatSource)(Merge(_))

    val out: Source[Array[Byte], _] =
      (Source.single[HydroPushSocketPacket](initialSnapshot) ++
        Source.single[HydroPushSocketPacket](versionCheck) ++
        liveSource)
        .map(packetToBytes)
        .watchTermination() { (_, done) =>
          done.onComplete { _ =>
            entityAccess.deregisterSnapshotListener(listener)
            queue.complete()
          }
        }

    Flow.fromSinkAndSourceCoupled(Sink.ignore, out)
  }

  // Note: This action manually implements what autowire normally does automatically. Unfortunately, autowire
  // doesn't seem to work for some reason.
  private def doScalaJsApiCall(path: String, argsMap: Map[String, ByteBuffer]): Array[Byte] = {
    val responseBuffer = scalaJsApiCaller(path, argsMap)

    val data: Array[Byte] = Array.ofDim[Byte](responseBuffer.remaining())
    responseBuffer.get(data)
    data.map(b => (b ^ ScalaJsApi.xorEncryptionByte).toByte)
  }
}
object InternalApi {
  trait ScalaJsApiCaller {
    def apply(path: String, argsMap: Map[String, ByteBuffer]): ByteBuffer
  }
}
