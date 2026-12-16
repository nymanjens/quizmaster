package hydro.common.websocket

import java.nio.ByteBuffer

import hydro.common.JsLoggingUtils.logExceptions
import hydro.common.websocket.WebsocketClient.TypeSpecificConversion
import org.scalajs.dom
import org.scalajs.dom._
import org.scalajs.dom.CloseEvent
import org.scalajs.dom.Event
import org.scalajs.dom.MessageEvent
import org.scalajs.dom.WebSocket

import scala.scalajs.js.typedarray._
import scala.scalajs.js.typedarray.ArrayBuffer

final class WebsocketClient[T] private (
    name: String,
    jsWebsocket: WebSocket,
    onClosedByClient: () => Unit,
)(implicit typeSpecificConversion: TypeSpecificConversion[T]) {

  def isOpen: Boolean = jsWebsocket.readyState == WebSocket.OPEN

  def send(message: T): Unit = logExceptions {
    typeSpecificConversion.send(jsWebsocket, message)
  }

  def close(): Unit = logExceptions {
    onClosedByClient()
    jsWebsocket.onopen = null
    jsWebsocket.onmessage = null
    jsWebsocket.onerror = null
    jsWebsocket.onclose = null
    if (jsWebsocket.readyState == WebSocket.CONNECTING || jsWebsocket.readyState == WebSocket.OPEN) {
      jsWebsocket.close()
    }
    WebsocketClient.logLine(name, "Closed WebSocket")
  }
}
object WebsocketClient {
  def open[T](
      name: String,
      websocketPath: String,
      onOpen: () => Unit = () => {},
      onMessageReceived: T => Unit,
      onError: () => Unit = () => {},
      onClose: () => Unit = () => {},
  )(implicit typeSpecificConversion: TypeSpecificConversion[T]): WebsocketClient[T] = {
    require(!websocketPath.startsWith("/"))

    logLine(name, "Opening...")
    val protocol = if (dom.window.location.protocol == "https:") "wss:" else "ws:"
    val jsWebsocket = new dom.WebSocket(s"${protocol}//${dom.window.location.host}/$websocketPath")
    var closedByClient = false
    val client = new WebsocketClient(
      name = name,
      jsWebsocket = jsWebsocket,
      onClosedByClient = () => { closedByClient = true },
    )

    jsWebsocket.binaryType = "arraybuffer"
    jsWebsocket.onmessage = (e: MessageEvent) =>
      if (!closedByClient) logExceptions {
        onMessageReceived(typeSpecificConversion.extractMessage(e))
      }
    jsWebsocket.onopen = (e: Event) =>
      if (!closedByClient) logExceptions {
        logLine(name, "Opened")
        onOpen()
      }
    jsWebsocket.onerror = (e: Event) =>
      if (!closedByClient) logExceptions {
        // Note: the given event turns out to be of type "error", but has an undefined message. This causes
        // ClassCastException when accessing it as a String
        val errorMessage = s"Error from WebSocket"
        logLine(name, errorMessage)
        onError()
      }
    jsWebsocket.onclose = (e: CloseEvent) =>
      if (!closedByClient) logExceptions {
        val errorMessage = s"WebSocket was closed"
        logLine(name, errorMessage)
        onClose()
      }

    client
  }

  private def logLine(name: String, line: String): Unit = console.log(s"  [$name] $line")

  trait TypeSpecificConversion[T] {
    def send(jsWebsocket: WebSocket, message: T): Unit
    def extractMessage(jsMessageEvent: MessageEvent): T
  }
  object TypeSpecificConversion {

    implicit object Binary extends TypeSpecificConversion[ByteBuffer] {

      override def send(jsWebsocket: WebSocket, message: ByteBuffer): Unit = {
        jsWebsocket.send(toArrayBuffer(message))
      }

      override def extractMessage(jsMessageEvent: MessageEvent): ByteBuffer =
        TypedArrayBuffer.wrap(jsMessageEvent.data.asInstanceOf[ArrayBuffer])

      private def toArrayBuffer(byteBuffer: ByteBuffer): ArrayBuffer = {
        val length = byteBuffer.remaining()
        val arrayBuffer = new ArrayBuffer(length)
        var arrayBufferView = new Int8Array(arrayBuffer)
        for (i <- 0 until length) {
          arrayBufferView.set(i, byteBuffer.get())
        }
        arrayBuffer
      }
    }

    implicit object ForStrings extends TypeSpecificConversion[String] {
      override def send(jsWebsocket: WebSocket, message: String): Unit = {
        jsWebsocket.send(message)
      }

      override def extractMessage(jsMessageEvent: MessageEvent): String = {
        jsMessageEvent.data.asInstanceOf[String]
      }
    }
  }
}
