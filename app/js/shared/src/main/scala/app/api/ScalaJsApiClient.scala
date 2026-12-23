package app.api

import java.nio.ByteBuffer

import app.api.ScalaJsApi._
import hydro.models.modification.EntityModification
import hydro.models.modification.EntityType
import autowire._
import boopickle.Default._
import app.api.Picklers._
import app.models.quiz.QuizState.Submission.SubmissionValue
import app.models.quiz.Team
import hydro.api.PicklableDbQuery
import hydro.api.ScalaJsApiRequest
import hydro.common.JsLoggingUtils.logExceptions
import hydro.models.Entity
import hydro.models.access.DbQuery
import org.scalajs.dom

import scala.collection.immutable.Seq
import scala.concurrent.Future
import scala.concurrent.Promise
import scala.concurrent.duration._
import scala.scalajs.concurrent.JSExecutionContext.Implicits.queue
import scala.scalajs.js
import scala.scalajs.js.typedarray._

trait ScalaJsApiClient {

  def getInitialData(): Future[GetInitialDataResponse]
  def getAllEntities(types: Seq[EntityType.any]): Future[GetAllEntitiesResponse]
  def persistEntityModifications(modifications: Seq[EntityModification]): Future[Unit]
  def executeDataQuery[E <: Entity](dbQuery: DbQuery[E]): Future[Seq[E]]
  def executeCountQuery(dbQuery: DbQuery[_ <: Entity]): Future[Int]
  def addOrGetTeam(uniqueName: String): Future[Team]
  def doTeamOrQuizStateUpdate(teamOrQuizStateUpdate: TeamOrQuizStateUpdate): Future[Unit]
}

object ScalaJsApiClient {

  private val requestTimeoutMillis: Int = 8000
  private val retryDelay: FiniteDuration = 500.milliseconds

  final class Impl extends ScalaJsApiClient {

    override def getInitialData() = {
      HttpGetAutowireClient[ScalaJsApi].getInitialData().call()
    }

    override def getAllEntities(types: Seq[EntityType.any]) = {
      RetryableHttpPostAutowireClient[ScalaJsApi].getAllEntities(types).call()
    }

    override def persistEntityModifications(modifications: Seq[EntityModification]) = {
      NonRetryableHttpPostAutowireClient[ScalaJsApi].persistEntityModifications(modifications).call()
    }

    override def executeDataQuery[E <: Entity](dbQuery: DbQuery[E]) = {
      val picklableDbQuery = PicklableDbQuery.fromRegular(dbQuery)
      RetryableHttpPostAutowireClient[ScalaJsApi]
        .executeDataQuery(picklableDbQuery)
        .call()
        .map(_.asInstanceOf[Seq[E]])
    }

    override def executeCountQuery(dbQuery: DbQuery[_ <: Entity]) = {
      val picklableDbQuery = PicklableDbQuery.fromRegular(dbQuery)
      RetryableHttpPostAutowireClient[ScalaJsApi].executeCountQuery(picklableDbQuery).call()
    }

    override def addOrGetTeam(uniqueName: String) = {
      RetryableHttpPostAutowireClient[ScalaJsApi].addOrGetTeam(uniqueName).call()
    }

    override def doTeamOrQuizStateUpdate(teamOrQuizStateUpdate: TeamOrQuizStateUpdate) = {
      NonRetryableHttpPostAutowireClient[ScalaJsApi]
        .doTeamOrQuizStateUpdate(teamOrQuizStateUpdate)
        .call()
    }

    private def decryptXor(byteBuffer: ByteBuffer): ByteBuffer = {
      val byteArray: Array[Byte] = Array.ofDim[Byte](byteBuffer.remaining())
      byteBuffer.get(byteArray)
      ByteBuffer.wrap(byteArray.map(b => (b ^ ScalaJsApi.xorEncryptionByte).toByte))
    }

    private def isTransientError(t: Throwable): Boolean = t match {
      case e: dom.ext.AjaxException =>
        val status = e.xhr.status
        status == 0 || status == 502 || status == 503 || status == 504
      case _ => false
    }

    private def withSingleRetry[T](retryable: Boolean)(op: => Future[T]): Future[T] = {
      if (!retryable) {
        op
      } else {
        op.recoverWith {
          case t if isTransientError(t) =>
            val delayPromise = Promise[Unit]()
            js.timers.setTimeout(retryDelay)(delayPromise.success(()))
            delayPromise.future.flatMap(_ => op)
        }
      }
    }

    private class HttpPostAutowireClient(retryable: Boolean)
        extends autowire.Client[ByteBuffer, Pickler, Pickler] {
      override def doCall(req: Request): Future[ByteBuffer] = {
        val url = "/scalajsapi/" + req.path.last
        withSingleRetry(retryable) {
          dom.ext.Ajax
            .post(
              url = url,
              data = Pickle.intoBytes(req.args),
              timeout = requestTimeoutMillis,
              responseType = "arraybuffer",
              headers = Map("Content-Type" -> "application/octet-stream"),
            )
            .map(r => decryptXor(TypedArrayBuffer.wrap(r.response.asInstanceOf[ArrayBuffer])))
        }
      }

      override def read[Result: Pickler](p: ByteBuffer) = Unpickle[Result].fromBytes(p)
      override def write[Result: Pickler](r: Result) = Pickle.intoBytes(r)
    }

    private object RetryableHttpPostAutowireClient extends HttpPostAutowireClient(retryable = true)
    private object NonRetryableHttpPostAutowireClient extends HttpPostAutowireClient(retryable = false)

    private object HttpGetAutowireClient extends autowire.Client[ByteBuffer, Pickler, Pickler] {
      override def doCall(req: Request): Future[ByteBuffer] = {
        require(req.args.isEmpty)
        val url = "/scalajsapi/" + req.path.last
        withSingleRetry(retryable = true) {
          dom.ext.Ajax
            .get(
              url = url,
              timeout = requestTimeoutMillis,
              responseType = "arraybuffer",
              headers = Map("Content-Type" -> "application/octet-stream"),
            )
            .map(r => decryptXor(TypedArrayBuffer.wrap(r.response.asInstanceOf[ArrayBuffer])))
        }
      }

      override def read[Result: Pickler](p: ByteBuffer) = Unpickle[Result].fromBytes(p)
      override def write[Result: Pickler](r: Result) = Pickle.intoBytes(r)
    }
  }
}
