package hydro.models.access

import app.api.ScalaJsApi.GetInitialDataResponse
import app.api.ScalaJsApi.HydroPushSocketPacket.StateSnapshot
import app.api.ScalaJsApiClient
import app.models.quiz.QuizState
import app.models.quiz.SubmissionEntity
import app.models.quiz.Team
import hydro.common.JsLoggingUtils.logExceptions
import hydro.models.Entity
import hydro.models.access.JsEntityAccess.Listener
import hydro.models.modification.EntityType

import scala.collection.immutable.Seq
import scala.concurrent.Future
import scala.scalajs.concurrent.JSExecutionContext.Implicits.queue

class JsEntityAccessImpl()(implicit
    apiClient: ScalaJsApiClient,
    getInitialDataResponse: GetInitialDataResponse,
    hydroPushSocketClientFactory: HydroPushSocketClientFactory,
) extends JsEntityAccess {

  private var latestSnapshot: StateSnapshot = getInitialDataResponse.initialSnapshot
  private var listeners: Seq[Listener] = Seq()
  private var isCallingListeners: Boolean = false

  // **************** Getters ****************//
  override def newQuery[E <: Entity: EntityType](): DbResultSet.Async[E] = {
    val entityType = implicitly[EntityType[E]]
    DbResultSet.fromExecutor(new DbQueryExecutor.Async[E] {
      override def data(dbQuery: DbQuery[E]): Future[Seq[E]] = {
        localEntitiesFor(entityType) match {
          case Some(entities) => Future.successful(executeLocalQuery(entities, dbQuery))
          case None           => apiClient.executeDataQuery(dbQuery)
        }
      }
      override def count(dbQuery: DbQuery[E]): Future[Int] = {
        localEntitiesFor(entityType) match {
          case Some(entities) => Future.successful(executeLocalQuery(entities, dbQuery).size)
          case None           => apiClient.executeCountQuery(dbQuery)
        }
      }
    })
  }

  // **************** Other ****************//
  override def registerListener(listener: Listener): Unit = {
    require(!isCallingListeners)

    listeners = listeners :+ listener
  }

  override def deregisterListener(listener: Listener): Unit = {
    require(!isCallingListeners)

    listeners = listeners.filter(_ != listener)
  }

  override def startCheckingForModifiedEntityUpdates(): Unit = {
    hydroPushSocketClientFactory.createClient(
      name = "HydroPushSocket[permanent]",
      onSnapshotReceived = snapshot => {
        val previousSnapshot = latestSnapshot
        latestSnapshot = snapshot

        val changedTypes = Set.newBuilder[EntityType.any]
        if (snapshot.teams != previousSnapshot.teams) {
          changedTypes += Team.Type
        }
        if (snapshot.quizState != previousSnapshot.quizState) {
          changedTypes += QuizState.Type
        }
        if (
          snapshot.submissionsChanged ||
          snapshot.quizState.submissions != previousSnapshot.quizState.submissions
        ) {
          changedTypes += SubmissionEntity.Type
        }

        val changed = changedTypes.result()
        if (changed.nonEmpty) {
          invokeListenersAsync(_.entityTypesChanged(changed))
        } else {
          Future.successful((): Unit)
        }
      },
    )
  }

  // **************** Private helper methods ****************//
  private def localEntitiesFor[E <: Entity](entityType: EntityType[E]): Option[Seq[E]] = {
    entityType match {
      case Team.Type      => Some(latestSnapshot.teams.asInstanceOf[Seq[E]])
      case QuizState.Type => Some(Seq(latestSnapshot.quizState).asInstanceOf[Seq[E]])
      case _              => None
    }
  }

  private def executeLocalQuery[E <: Entity](entities: Seq[E], dbQuery: DbQuery[E]): Seq[E] = {
    var result = entities.filter(dbQuery.filter.apply)
    for (sorting <- dbQuery.sorting) {
      result = result.sorted(sorting.toOrdering)
    }
    for (limit <- dbQuery.limit) {
      result = result.take(limit)
    }
    result
  }

  private def invokeListenersAsync(func: Listener => Unit): Future[Unit] = {
    Future {
      logExceptions {
        require(!isCallingListeners)
        isCallingListeners = true
        try {
          listeners.foreach(func)
        } finally {
          isCallingListeners = false
        }
      }
    }
  }
}
