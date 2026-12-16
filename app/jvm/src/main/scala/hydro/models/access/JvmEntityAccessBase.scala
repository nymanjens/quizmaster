package hydro.models.access

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

import app.api.ScalaJsApi.HydroPushSocketPacket.StateSnapshot
import app.models.access.ModelFields
import app.models.quiz.QuizState
import app.models.quiz.SubmissionEntity
import app.models.quiz.Team
import app.models.user.User
import hydro.common.LoggingUtils.logExceptions
import hydro.common.time.Clock
import hydro.models.access.DbQueryImplicits._
import hydro.models.modification.EntityModification
import hydro.models.modification.EntityType
import hydro.models.Entity
import net.jcip.annotations.GuardedBy

import scala.collection.JavaConverters._
import scala.collection.immutable.Seq
import scala.collection.mutable
import scala.concurrent._
import scala.concurrent.Future

abstract class JvmEntityAccessBase(implicit clock: Clock) extends EntityAccess {

  // lazy val because dropAndCreateTables() can be called before first fetch
  private lazy val inMemoryEntityDatabase: InMemoryEntityDatabase = new InMemoryEntityDatabase(
    entitiesFetcher = new InMemoryEntityDatabase.EntitiesFetcher {
      override def fetch[E <: Entity](entityType: EntityType[E]): Seq[E] = Seq()
    },
    sortings = sortings,
  )

  private val snapshotListeners: CopyOnWriteArrayList[StateSnapshot => Unit] =
    new CopyOnWriteArrayList()

  // **************** Methods to be overridden ****************//
  protected def sortings: InMemoryEntityDatabase.Sortings = InMemoryEntityDatabase.Sortings.create

  // **************** Getters ****************//
  override def newQuery[E <: Entity: EntityType]() = DbResultSet.fromExecutor(queryExecutor[E].asAsync)
  def newQuerySync[E <: Entity: EntityType](): DbResultSet.Sync[E] =
    DbResultSet.fromExecutor(queryExecutor)

  def queryExecutor[E <: Entity: EntityType]: DbQueryExecutor.Sync[E] = inMemoryEntityDatabase.queryExecutor

  def currentSnapshot(submissionsChanged: Boolean = false): StateSnapshot = {
    StateSnapshot(
      teams = newQuerySync[Team]().sort(DbQuery.Sorting.ascBy(ModelFields.Team.index)).data(),
      quizState = newQuerySync[QuizState]()
        .findOne(ModelFields.QuizState.id === QuizState.onlyPossibleId)
        .getOrElse(QuizState.nullInstance),
      serverTimeEpochMillis = clock.nowInstant.toEpochMilli,
      submissionsChanged = submissionsChanged,
    )
  }

  def registerSnapshotListener(listener: StateSnapshot => Unit): Unit = {
    snapshotListeners.add(listener)
  }

  def deregisterSnapshotListener(listener: StateSnapshot => Unit): Unit = {
    snapshotListeners.remove(listener)
  }

  // **************** Setters ****************//
  def persistEntityModifications(modifications: EntityModification*)(implicit user: User): Unit = {
    persistEntityModifications(modifications.toVector)
  }

  def persistEntityModifications(modifications: Seq[EntityModification])(implicit user: User): Unit = {
    Await.ready(persistEntityModificationsAsync(modifications), scala.concurrent.duration.Duration.Inf)
  }

  def persistEntityModificationsAsync(
      modifications: Seq[EntityModification]
  )(implicit user: User): Future[Unit] = {
    EntityModificationAsyncProcessor.processAsync(modifications)
  }

  // ********** Private inner types ********** //
  private object EntityModificationAsyncProcessor {
    @GuardedBy("this")
    private val alreadySeenAddsAndRemoves: mutable.Set[EntityModification] = mutable.Set()

    private val singleThreadedExecutor =
      ExecutionContext.fromExecutorService(Executors.newSingleThreadExecutor())

    def processAsync(modifications: Seq[EntityModification])(implicit user: User): Future[Unit] =
      this.synchronized {
        val uniqueModifications = modifications.filterNot(alreadySeenAddsAndRemoves)
        alreadySeenAddsAndRemoves ++= uniqueModifications.filter(m =>
          m.isInstanceOf[EntityModification.Add[_]] || m.isInstanceOf[EntityModification.Remove[_]]
        )
        Future(processSync(uniqueModifications))(singleThreadedExecutor)
      }

    private def processSync(modifications: Seq[EntityModification])(implicit user: User): Unit =
      logExceptions {

        // Returns true if an existing modification makes the given one irrelevant.
        def eclipsedByExistingModification(
            modification: EntityModification,
            existingModifications: Iterable[EntityModification],
        ): Boolean = {
          val existingEntities = existingModifications.toStream
            .filter(_.entityId == modification.entityId)
            .filter(_.entityType == modification.entityType)
            .toSet
          val entityAlreadyRemoved =
            existingEntities.exists(_.isInstanceOf[EntityModification.Remove[_]])
          modification match {
            case _: EntityModification.Add[_]    => existingEntities.nonEmpty
            case _: EntityModification.Update[_] => entityAlreadyRemoved
            case _: EntityModification.Remove[_] => false // Always allow removes to fix inconsistencies
          }
        }

        val existingModifications: mutable.Set[EntityModification] = mutable.Set()
        var anyApplied = false
        var submissionsChanged = false

        for (modification <- modifications) {
          if (eclipsedByExistingModification(modification, existingModifications)) {
            println(s"  Note: Modification marked as duplicate: modification = $modification")
          } else {
            existingModifications += modification
            inMemoryEntityDatabase.update(modification)
            anyApplied = true
            if (modification.entityType == SubmissionEntity.Type) {
              submissionsChanged = true
            }
          }
        }

        if (anyApplied) {
          val snapshot = currentSnapshot(submissionsChanged = submissionsChanged)
          for (listener <- snapshotListeners.asScala) {
            try {
              listener(snapshot)
            } catch {
              case t: Throwable =>
                println(s"  Caught exception in snapshot listener: $t")
                t.printStackTrace()
            }
          }
        }
      }
  }
}
