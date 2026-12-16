package hydro.models.access

import java.time.Instant

import app.api.ScalaJsApi.HydroPushSocketPacket.StateSnapshot
import app.common.FixedPointNumber
import app.models.access.JvmEntityAccess
import app.models.quiz.QuizState
import app.models.quiz.QuizState.Submission.SubmissionValue
import app.models.quiz.SubmissionEntity
import app.models.quiz.Team
import app.models.user.User.onlyUser
import hydro.common.time.Clock
import hydro.common.time.LocalDateTime
import hydro.models.modification.EntityModification
import org.junit.runner._
import org.specs2.mutable.Specification
import org.specs2.runner._

import scala.collection.mutable

@RunWith(classOf[JUnitRunner])
class JvmEntityAccessSnapshotTest extends Specification {

  private def newTestEntityAccess(
      fixedInstant: Instant = Instant.ofEpochMilli(1700000000000L)
  ): JvmEntityAccess = {
    implicit val clock: Clock = new Clock {
      override def now: LocalDateTime = LocalDateTime.of(2023, java.time.Month.NOVEMBER, 14, 0, 0)
      override def nowInstant: Instant = fixedInstant
    }
    new JvmEntityAccess()
  }

  "currentSnapshot returns nullInstance QuizState before any QuizState is persisted" in {
    val entityAccess = newTestEntityAccess()
    val snapshot = entityAccess.currentSnapshot()

    snapshot.teams must beEmpty
    snapshot.quizState mustEqual QuizState.nullInstance
    snapshot.serverTimeEpochMillis mustEqual 1700000000000L
    snapshot.submissionsChanged mustEqual false
  }

  "snapshot listeners receive sorted teams, updated QuizState, and submissionsChanged flag" in {
    val entityAccess = newTestEntityAccess()
    val received = mutable.Buffer[StateSnapshot]()
    entityAccess.registerSnapshotListener(received += _)

    val teamB = Team(name = "Team B", score = FixedPointNumber(2), index = 1)
    val teamA = Team(name = "Team A", score = FixedPointNumber(5), index = 0)
    entityAccess.persistEntityModifications(
      EntityModification.createAddWithRandomId(teamB),
      EntityModification.createAddWithRandomId(teamA),
    )

    received must haveSize(1)
    received.last.teams.map(_.name) mustEqual Seq("Team A", "Team B")
    received.last.submissionsChanged mustEqual false

    val updatedQuizState = QuizState.nullInstance.copy(roundIndex = 0, questionIndex = 1)
    val submission = SubmissionEntity(
      teamId = received.last.teams.head.id,
      roundIndex = 0,
      questionIndex = 1,
      createTime = Instant.ofEpochMilli(1700000000000L),
      value = SubmissionValue.FreeTextAnswer("42"),
      isCorrectAnswer = Some(true),
      points = FixedPointNumber(1),
      scored = false,
    )
    entityAccess.persistEntityModifications(
      EntityModification.Add(updatedQuizState),
      EntityModification.createAddWithRandomId(submission),
    )

    received must haveSize(2)
    received.last.quizState.roundIndex mustEqual 0
    received.last.quizState.questionIndex mustEqual 1
    received.last.submissionsChanged mustEqual true
  }

  "a throwing snapshot listener does not prevent subsequent listeners from receiving snapshots" in {
    val entityAccess = newTestEntityAccess()
    val received = mutable.Buffer[StateSnapshot]()

    entityAccess.registerSnapshotListener(_ => throw new RuntimeException("boom"))
    entityAccess.registerSnapshotListener(received += _)

    entityAccess.persistEntityModifications(
      EntityModification.createAddWithRandomId(Team(name = "Team A", score = FixedPointNumber(0), index = 0))
    )

    received must haveSize(1)
    received.last.teams.map(_.name) mustEqual Seq("Team A")
  }

  "deregistered listeners no longer receive snapshots" in {
    val entityAccess = newTestEntityAccess()
    val received = mutable.Buffer[StateSnapshot]()
    val listener: StateSnapshot => Unit = received += _

    entityAccess.registerSnapshotListener(listener)
    entityAccess.deregisterSnapshotListener(listener)

    entityAccess.persistEntityModifications(
      EntityModification.createAddWithRandomId(Team(name = "Team A", score = FixedPointNumber(0), index = 0))
    )

    received must beEmpty
  }
}
