package app.flux.react.app.quiz

import scala.collection.immutable.Seq
import hydro.jsfacades.ReactBeautifulDnd
import hydro.jsfacades.ReactBeautifulDnd.OnDragEndHandler
import app.api.ScalaJsApiClient
import app.common.AnswerBullet
import app.common.FixedPointNumber
import app.common.LocalStorageClient
import app.flux.action.AppActions
import app.flux.controllers.SoundEffectController
import app.flux.router.AppPages
import app.flux.stores.quiz.TeamsAndQuizStateStore
import app.models.quiz.config.QuizConfig
import app.models.quiz.QuizState
import app.models.quiz.Team
import app.models.quiz.config.QuizConfig.Question
import app.models.quiz.QuizState.Submission.SubmissionValue
import hydro.common.I18n
import hydro.common.JsLoggingUtils.logExceptions
import hydro.common.time.Clock
import hydro.common.time.JavaTimeImplicits._
import hydro.common.GuavaReplacement
import hydro.flux.action.Dispatcher
import hydro.flux.react.HydroReactComponent
import hydro.flux.react.uielements.PageHeader
import hydro.flux.react.uielements.input.TextInput
import hydro.flux.react.uielements.Bootstrap.Variant
import hydro.flux.react.ReactVdomUtils.<<
import hydro.flux.react.ReactVdomUtils.^^
import hydro.flux.react.uielements.Bootstrap
import hydro.flux.router.RouterContext
import japgolly.scalajs.react._
import japgolly.scalajs.react.vdom.html_<^._
import org.scalajs.dom

import scala.collection.mutable
import scala.concurrent.Future
import scala.scalajs.concurrent.JSExecutionContext.Implicits.queue
import scala.scalajs.js
import scala.util.Failure
import scala.util.Success

final class TeamControllerView(implicit
    pageHeader: PageHeader,
    i18n: I18n,
    dispatcher: Dispatcher,
    clock: Clock,
    quizConfig: QuizConfig,
    soundEffectController: SoundEffectController,
    scalaJsApiClient: ScalaJsApiClient,
    teamEditor: TeamEditor,
    teamsAndQuizStateStore: TeamsAndQuizStateStore,
    questionComponent: QuestionComponent,
    submissionsSummaryChart: SubmissionsSummaryChart,
    submissionsSummaryTable: SubmissionsSummaryTable,
) {

  // **************** API ****************//
  def apply(teamId: Long, router: RouterContext): VdomElement = {
    <.span(
      ^.className := "team-controller-view",
      teamId match {
        case -1     => CreateTeamForm(router)
        case teamId => Controller(teamId, router)
      },
    )
  }

  def forTeamSelection(router: RouterContext): VdomElement = {
    apply(teamId = -1, router = router)
  }

  private object CreateTeamForm extends HydroReactComponent {

    // **************** API ****************//
    def apply(router: RouterContext): VdomElement = {
      component(Props(router))
    }

    // **************** Implementation of HydroReactComponent methods ****************//
    override protected val config =
      ComponentConfig(backendConstructor = new Backend(_), initialState = State())

    // **************** Implementation of HydroReactComponent types ****************//
    protected case class Props(router: RouterContext)
    protected case class State(
        isSubmitting: Boolean = false,
        showError: Boolean = false,
    )

    protected class Backend($ : BackendScope[Props, State]) extends BackendBase($) with WillUnmount {

      private val teamNameInputRef = TextInput.ref()
      private var isMounted: Boolean = true

      override def willUnmount(props: Props, state: State): Callback = Callback {
        isMounted = false
      }

      override def render(props: Props, state: State): VdomElement = logExceptions {
        <.form(
          ^.className := "create-team-form",
          ^.onSubmit ==> { (e: ReactEventFromHtml) =>
            e.preventDefault()
            val name = teamNameInputRef().valueOrDefault.trim
            if (name.nonEmpty && !state.isSubmitting) {
              $.modState(_.copy(isSubmitting = true, showError = false)) >>
                Callback {
                  getOrCreateTeam(name = name).onComplete {
                    case Success(team) =>
                      logExceptions {
                        LocalStorageClient.setCurrentTeamName(team.name)
                        props.router.setPage(AppPages.TeamController(team.id))
                      }
                    case Failure(_) =>
                      logExceptions {
                        if (isMounted) {
                          $.modState(_.copy(isSubmitting = false, showError = true)).runNow()
                        }
                      }
                  }
                }
            } else {
              Callback.empty
            }
          },
          Bootstrap.FormGroup(
            <.label(i18n("app.enter-team-name")),
            <.div(
              TextInput(
                ref = teamNameInputRef,
                name = "team-name",
                focusOnMount = true,
                disabled = state.isSubmitting,
                defaultValue = LocalStorageClient.getCurrentTeamName() getOrElse "",
              )
            ),
          ),
          <<.ifThen(state.showError) {
            Bootstrap.Alert(Variant.danger)(
              i18n("app.sending-data-to-server-failed")
            )
          },
          <.div(
            Bootstrap.Button(Variant.primary, tpe = "submit")(
              ^.disabled := state.isSubmitting,
              i18n("app.submit"),
            )
          ),
        )
      }

      private def getOrCreateTeam(name: String): Future[Team] = {
        teamsAndQuizStateStore.addOrGetTeam(name = name)
      }
    }
  }

  object Controller extends HydroReactComponent {

    def apply(teamId: Long, router: RouterContext): VdomElement = {
      component(Props(teamId, router))
    }

    // **************** Implementation of HydroReactComponent methods ****************//
    override protected val config =
      ComponentConfig(backendConstructor = new Backend(_), initialState = State())
        .withStateStoresDependencyFromProps { props =>
          StateStoresDependency(
            teamsAndQuizStateStore,
            oldState => {
              val maybeStoreState = teamsAndQuizStateStore.state
              val storeState = teamsAndQuizStateStore.stateOrEmpty
              oldState.copy(
                hasLoadedStoreState = maybeStoreState.isDefined,
                quizState = storeState.quizState,
                teams = storeState.teams,
                maybeTeam = storeState.teams.find(_.id == props.teamId),
              )
            },
          )
        }

    // **************** Private helper methods ****************//
    private def makeSoundsAndAlert(
        oldQuizState: QuizState,
        newQuizState: QuizState,
        thisTeamId: Long,
    ): Unit = {
      val newSubmissionsByThisTeam = {
        val oldSubmissionIds = oldQuizState.submissions.map(_.id).toSet
        newQuizState.submissions
          .filterNot(s => oldSubmissionIds.contains(s.id))
          .filter(_.teamId == thisTeamId)
      }

      // Don't make a sound when the curent submissions are being compared to those of a different
      // question. This includes the case where we're coming from QuizState.nullInstance.
      val questionChanged = oldQuizState.questionIndex != newQuizState.questionIndex ||
        oldQuizState.roundIndex != newQuizState.roundIndex

      // Make sound and alert for new submissions
      for {
        question <- newQuizState.maybeQuestion
        if !questionChanged
        // Only process the most recent submission by this team
        submission <- newSubmissionsByThisTeam.lastOption
      } {
        if (question.isInstanceOf[Question.DoubleQ]) {
          val isCorrect = submission.isCorrectAnswer == Some(true)
          soundEffectController.playRevealingSubmission(correct = isCorrect)
          if (isCorrect) {
            doVibrate()
          }
        } else {
          if (question.onlyFirstGainsPoints && submission.value == SubmissionValue.PressedTheOneButton) {
            // Stopped the timer
            soundEffectController.playNewSubmission()
            doVibrate()
          }
        }
      }
    }

    private def doVibrate(): Unit = logExceptions {
      val nav = dom.window.navigator.asInstanceOf[js.Dynamic]
      if (!js.isUndefined(nav.vibrate) && nav.vibrate != null) {
        nav.vibrate(400)
      }
    }

    // **************** Implementation of HydroReactComponent types ****************//
    protected case class Props(
        teamId: Long,
        router: RouterContext,
    )
    protected case class State(
        hasLoadedStoreState: Boolean = false,
        quizState: QuizState = QuizState.nullInstance,
        teams: Seq[Team] = Seq(),
        maybeTeam: Option[Team] = None,
        isSubmitting: Boolean = false,
        orderItemsOverride: Option[(String, Seq[Question.OrderItems.Item])] = None,
    )

    protected class Backend($ : BackendScope[Props, State])
        extends BackendBase($)
        with DidMount
        with DidUpdate
        with WillUnmount {

      private val freeTextAnswerInputRef = TextInput.ref()

      private val multipleAnswersInputRefs =
        GuavaReplacement.LoadingCache.fromLoader[Int, TextInput.Reference](_ => TextInput.ref())

      private var timerExpiryHandle: Option[Int] = None
      private var isMounted: Boolean = true

      override def didMount(props: Props, state: State): Callback = Callback {
        logExceptions {
          syncTimerExpiryTimeout(state.quizState)
          maybeRedirectToRematchedTeam(props, state)
        }
      }

      override def didUpdate(
          prevProps: Props,
          currentProps: Props,
          prevState: State,
          currentState: State,
      ): Callback = Callback {
        logExceptions {
          maybeRedirectToRematchedTeam(currentProps, currentState)
          if (prevState.quizState != currentState.quizState) {
            syncTimerExpiryTimeout(currentState.quizState)
            if (prevProps.teamId == currentProps.teamId) {
              makeSoundsAndAlert(
                oldQuizState = prevState.quizState,
                newQuizState = currentState.quizState,
                thisTeamId = currentProps.teamId,
              )
            }
          }
        }
      }

      override def willUnmount(props: Props, state: State): Callback = Callback {
        logExceptions {
          isMounted = false
          clearTimerExpiryTimeout()
        }
      }

      private def clearTimerExpiryTimeout(): Unit = {
        timerExpiryHandle.foreach(dom.window.clearTimeout)
        timerExpiryHandle = None
      }

      private def syncTimerExpiryTimeout(quizState: QuizState): Unit = {
        clearTimerExpiryTimeout()
        for {
          question <- quizState.maybeQuestion
          if question.shouldShowTimer(quizState.questionProgressIndex)
          if quizState.timerState.timerRunning
        } {
          val remainingMillis = (question.maxTime - quizState.timerState.elapsedTime()).toMillis
          if (remainingMillis >= 0) {
            timerExpiryHandle = Some(
              dom.window.setTimeout(
                () =>
                  logExceptions {
                    timerExpiryHandle = None
                    if (isMounted) {
                      $.forceUpdate.runNow()
                    }
                  },
                (remainingMillis + 50).toDouble,
              )
            )
          }
        }
      }

      private def findRematchedTeam(state: State): Option[Team] = {
        if (state.hasLoadedStoreState && state.maybeTeam.isEmpty) {
          for {
            savedName <- LocalStorageClient.getCurrentTeamName()
            matchedTeam <- state.teams.find(t => Team.areEquivalentTeamNames(t.name, savedName))
          } yield matchedTeam
        } else {
          None
        }
      }

      private def maybeRedirectToRematchedTeam(props: Props, state: State): Unit = {
        for (matchedTeam <- findRematchedTeam(state)) {
          if (matchedTeam.id != props.teamId) {
            props.router.setPage(AppPages.TeamController(matchedTeam.id))
          }
        }
      }

      override def render(props: Props, state: State): VdomElement = logExceptions {
        if (!state.hasLoadedStoreState || findRematchedTeam(state).isDefined) {
          <.div(
            ^.className := "team-loading",
            Bootstrap.FontAwesomeIcon("circle-o-notch", spin = true),
            " ",
            i18n("app.loading"),
            "...",
          )
        } else {
          state.maybeTeam match {
            case None       => CreateTeamForm(props.router)
            case Some(team) => controller(state)(team, state.quizState, props.router)
          }
        }
      }

      private def controller(state: State)(implicit
          team: Team,
          quizState: QuizState,
          router: RouterContext,
      ): VdomElement = {
        val questionKey = s"${quizState.roundIndex}-${quizState.questionIndex}"
        <.span(
          <.div(
            ^.className := "team-header",
            <.div(
              ^.className := "team-name",
              team.name,
              " ",
              TeamIcon(team),
              " ",
              Bootstrap.Label(Variant.info)(
                ^.className := "team-score-badge",
                formatScore(team.score),
              ),
            ),
            chooseOtherTeamLink(),
          ),
          quizState.maybeQuestion match {
            case Some(question) if showSubmissionForm(question) =>
              <.div(
                ^.key := s"question-form-$questionKey",
                <.div(^.className := "question", question.textualQuestion),
                question match {
                  case q: Question.OrderItems      => orderItemsForm(q, questionKey, state)
                  case q: Question.MultipleAnswers => multipleAnswersForm(q, state)
                  case q: Question.MultipleQuestions =>
                    multipleAnswersForm(q, state, subQuestions = q.subQuestions.map(_.question))
                  case _ if question.showSingleAnswerButtonToTeams => singleAnswerButton(question, state)
                  case _ if question.isMultipleChoice              => multipleChoiceAnswerButtons(question, state)
                  case _                                           => freeTextAnswerForm(question, state)
                },
              )
            case _ if quizState.quizHasEnded =>
              <.div(
                submissionsSummaryChart(selectedTeamId = Some(team.id)),
                submissionsSummaryTable(selectedTeamId = Some(team.id)),
              )
            case _ =>
              waitingStatus(quizState)
          },
        )
      }

      private def formatScore(score: FixedPointNumber): String = {
        if (score == FixedPointNumber(1)) i18n("app.1-point")
        else i18n("app.n-points", score.toString)
      }

      private def waitingStatus(quizState: QuizState): VdomElement = {
        <.div(
          ^.className := "waiting-status",
          <<.ifThen(!quizState.quizIsBeingSetUp && !quizState.quizHasEnded) {
            <.div(
              ^.className := "waiting-context",
              i18n("app.round-i-of-n", quizState.roundIndex + 1, quizConfig.rounds.size),
              s": ${quizState.round.name}",
              <<.ifThen(quizState.maybeQuestion.isDefined) {
                <.span(
                  " • ",
                  i18n("app.question-i-of-n", quizState.questionIndex + 1, quizState.round.questions.size),
                )
              },
            )
          },
          <.div(^.className := "waiting-message", i18n("app.waiting-for-the-next-question")),
        )
      }

      private def chooseOtherTeamLink()(implicit router: RouterContext): VdomNode = {
        <.div(
          ^.className := "choose-other-team",
          <.a(
            ^.href := "javascript:void(0)",
            ^.onClick ==> { (e: ReactEventFromHtml) =>
              e.preventDefault()
              router.setPage(AppPages.TeamSelection)
              Callback.empty
            },
            "<< ",
            i18n("app.choose-other-team"),
          ),
        )
      }

      private def singleAnswerButton(question: Question, state: State)(implicit
          team: Team,
          quizState: QuizState,
      ): VdomNode = {
        val canSubmitResponse = quizState.canSubmitResponse(team)

        Bootstrap.Button(
          variant = Variant.primary
        )(
          ^.className := "the-one-button",
          ^.disabled := !canSubmitResponse || state.isSubmitting,
          ^.onClick --> submitResponse(SubmissionValue.PressedTheOneButton),
          if (question.onlyFirstGainsPoints) {
            i18n("app.stop-the-timer-and-give-the-answer")
          } else {
            i18n("app.indicate-that-you-have-written-down-your-answer")
          },
        )
      }

      private def multipleChoiceAnswerButtons(question: Question, state: State)(implicit
          team: Team,
          quizState: QuizState,
      ): VdomNode = {
        val choices = question.maybeTextualChoices.get
        val maybeCurrentSubmissionValue =
          quizState.submissions.filter(_.teamId == team.id).map(_.value).lastOption
        val canSubmitResponse = quizState.canSubmitResponse(team)
        val showSubmissionCorrectness =
          question.onlyFirstGainsPoints || question.answerIsVisible(quizState.questionProgressIndex)

        <.ul(
          ^.className := "multiple-choice-answer-buttons",
          (for ((choice, answerBullet) <- choices zip AnswerBullet.all)
            yield {
              val thisChoiceSubmissionValue = SubmissionValue.MultipleChoiceAnswer(answerBullet.answerIndex)
              val thisChoiceWasChosen = maybeCurrentSubmissionValue == Some(thisChoiceSubmissionValue)
              val thisChoiceIsCorrectAnswer = question.isCorrectAnswer(thisChoiceSubmissionValue) ==
                Some(true)

              <.li(
                ^.key := s"choice-${answerBullet.answerIndex}-$choice",
                Bootstrap.Button(
                  variant = if (thisChoiceWasChosen) Variant.primary else Variant.default
                )(
                  ^.disabled := !canSubmitResponse || state.isSubmitting,
                  ^.onClick --> submitResponse(thisChoiceSubmissionValue),
                  ^^.ifThen(thisChoiceWasChosen && showSubmissionCorrectness) {
                    ^.className := (if (thisChoiceIsCorrectAnswer) "correct" else "incorrect")
                  },
                  answerBullet.toVdomNode,
                  <.span(
                    choice
                  ),
                ),
              )
            }).toVdomArray,
        )
      }

      private def freeTextAnswerForm(
          question: Question,
          state: State,
      )(implicit
          team: Team,
          quizState: QuizState,
      ): VdomNode = {
        val maybeCurrentSubmission = quizState.submissions.filter(_.teamId == team.id).lastOption
        val maybeCurrentSubmissionText =
          maybeCurrentSubmission.map(_.value).flatMap {
            case SubmissionValue.FreeTextAnswer(a) => Some(a)
            case _                                 => None
          }
        val canSubmitResponse = quizState.canSubmitResponse(team)
        val showSubmissionCorrectness =
          question.onlyFirstGainsPoints || question.answerIsVisible(quizState.questionProgressIndex)

        <.form(
          ^.className := "free-text-answer-form",
          ^.onSubmit ==> { (e: ReactEventFromHtml) =>
            e.preventDefault()
            val answer = freeTextAnswerInputRef().valueOrDefault.trim
            val alreadySubmittedThisValue = maybeCurrentSubmission.exists { submission =>
              submission.value match {
                case SubmissionValue.FreeTextAnswer(`answer`) => true
                case _                                        => false
              }
            }
            if (!canSubmitResponse || state.isSubmitting || answer.isEmpty || alreadySubmittedThisValue) {
              Callback.empty
            } else {
              submitResponse(SubmissionValue.FreeTextAnswer(answer))
            }
          },
          Bootstrap.FormGroup(
            <.label(i18n("app.enter-your-answer"), ":"),
            <.div(
              TextInput(
                ref = freeTextAnswerInputRef,
                name = "answer",
                focusOnMount = true,
                disabled = !canSubmitResponse || state.isSubmitting,
                extraTagMods = Seq(^.autoComplete := "off"),
              )
            ),
          ),
          <.div(
            Bootstrap.Button(Variant.primary, tpe = "submit")(
              ^.disabled := !canSubmitResponse || state.isSubmitting,
              i18n("app.submit"),
            )
          ),
          <<.ifDefined(maybeCurrentSubmissionText) { currentSubmissionText =>
            <.div(
              ^.className := "you-submitted",
              i18n("app.you-submitted"),
              ": ",
              <.span(
                ^^.ifThen(showSubmissionCorrectness) {
                  ^.className := (if (maybeCurrentSubmission.get.isCorrectAnswer == Some(true)) "correct"
                                  else "incorrect")
                },
                currentSubmissionText,
              ),
            )
          },
        )
      }

      private def multipleAnswersForm(
          question: Question.MultipleAnswersBase,
          state: State,
          subQuestions: Seq[String] = null,
      )(implicit
          team: Team,
          quizState: QuizState,
      ): VdomNode = {
        val maybeSubQuestions = Option(subQuestions)
        val maybeCurrentSubmission = quizState.submissions.filter(_.teamId == team.id).lastOption
        val maybeCurrentSubmissionAnswers =
          maybeCurrentSubmission.map(_.value).flatMap {
            case SubmissionValue.MultipleTextAnswers(a) => Some(a)
            case _                                      => None
          }
        val canSubmitResponse = quizState.canSubmitResponse(team)
        val showSubmissionCorrectness =
          question.onlyFirstGainsPoints || question.answerIsVisible(quizState.questionProgressIndex)

        <.form(
          ^.className := "multiple-answers-form",
          ^.onSubmit ==> { (e: ReactEventFromHtml) =>
            e.preventDefault()

            val answerTexts =
              for (index <- question.answerStrings.indices)
                yield multipleAnswersInputRefs.get(index).apply().valueOrDefault.trim
            val answers = question.createAutogradedAnswers(answerTexts.map(makeWhitespaceVisible))

            val alreadySubmittedThisValue = maybeCurrentSubmission.exists { submission =>
              submission.value match {
                case SubmissionValue.MultipleTextAnswers(`answers`) => true
                case _                                              => false
              }
            }
            if (
              !canSubmitResponse || state.isSubmitting || answerTexts.forall(_.isEmpty) ||
              alreadySubmittedThisValue
            ) {
              Callback.empty
            } else {
              submitResponse(
                SubmissionValue.MultipleTextAnswers(answers)
              )
            }
          },
          Bootstrap.FormGroup(
            <.label(i18n("app.enter-your-answers"), ":"), {
              for (index <- question.answerStrings.indices) yield {
                <.div(
                  ^.key := s"answer-$index",
                  <<.ifDefined(maybeSubQuestions) { subQuestions =>
                    <.div(
                      <.label(
                        subQuestions(index)
                      )
                    )
                  },
                  TextInput(
                    ref = multipleAnswersInputRefs.get(index),
                    name = s"answer-$index",
                    focusOnMount = index == 0,
                    disabled = !canSubmitResponse || state.isSubmitting,
                    extraTagMods = Seq(^.autoComplete := "off"),
                  ),
                )
              }
            }.toVdomArray,
          ),
          <.div(
            Bootstrap.Button(Variant.primary, tpe = "submit")(
              ^.disabled := !canSubmitResponse || state.isSubmitting,
              i18n("app.submit"),
            )
          ),
          <<.ifDefined(maybeCurrentSubmissionAnswers) { currentSubmissionAnswers =>
            <.div(
              ^.className := "you-submitted",
              i18n("app.you-submitted"),
              ": ",
              <.ul(
                {
                  for ((submittedAnswer, index) <- currentSubmissionAnswers.zipWithIndex) yield {
                    <.li(
                      ^.key := s"submitted-answer-$index",
                      ^^.ifThen(showSubmissionCorrectness) {
                        ^.className := (if (submittedAnswer.isCorrectAnswer) "correct" else "incorrect")
                      },
                      submittedAnswer.text,
                    )
                  }
                }.toVdomArray
              ),
            )
          },
        )
      }

      private def orderItemsForm(
          question: Question.OrderItems,
          questionKey: String,
          state: State,
      )(implicit
          team: Team,
          quizState: QuizState,
      ): VdomNode = {
        val canSubmitResponse = quizState.canSubmitResponse(team)
        val maybeCurrentSubmission = quizState.submissions.filter(_.teamId == team.id).lastOption
        val maybeCurrentSubmissionText =
          maybeCurrentSubmission.map(_.value).flatMap {
            case SubmissionValue.FreeTextAnswer(a) => Some(a)
            case _                                 => None
          }
        val showSubmissionCorrectness =
          question.onlyFirstGainsPoints || question.answerIsVisible(quizState.questionProgressIndex)
        val items =
          state.orderItemsOverride
            .collect { case (`questionKey`, overrideItems) => overrideItems }
            .orElse(
              maybeCurrentSubmissionText
                .filter(question.isValidAnswerString)
                .map(_.map(question.itemFromCharacterCode))
            )
            .getOrElse(question.itemsInAlphabeticalOrder)
        val currentOrderString = items.map(question.toCharacterCode).mkString
        val alreadySubmittedThisOrder = maybeCurrentSubmissionText.contains(currentOrderString)

        <.div(
          ^.className := "order-items-form",
          if (canSubmitResponse) {
            ReactBeautifulDnd.DragDropContext(onDragEndHandler = onDragEndHandler(items, questionKey))(
              ReactBeautifulDnd.Droppable(droppableId = "droppable") { (provided, snapshot) =>
                <.ul(
                  ^.className := "order-items-answer-buttons",
                  rawTagMod("ref", provided.innerRef),
                  (for ((item, index) <- items.zipWithIndex)
                    yield {
                      ReactBeautifulDnd.Draggable(
                        key = s"draggable-${item.item}",
                        draggableId = item.item,
                        index = index,
                      ) { (provided, snapshot) =>
                        <.li(toTagMods(provided.draggableProps) ++ toTagMods(provided.dragHandleProps): _*)(
                          ^.key := s"item-${item.item}",
                          rawTagMod("ref", provided.innerRef),
                          <.div(
                            ^.className := "draggable-button",
                            Bootstrap.FontAwesomeIcon("arrows-v"),
                            " ",
                            s"${question.toCharacterCode(item)}/ ${item.item}",
                          ),
                        )
                      }
                    }).toVdomArray,
                )
              }
            )
          } else {
            <<.ifDefined(maybeCurrentSubmissionText.filter(question.isValidAnswerString)) { submissionText =>
              val submittedItems = submissionText.map(question.itemFromCharacterCode)
              <.ul(
                ^.className := "order-items-answer-buttons",
                (for (item <- submittedItems)
                  yield <.li(
                    ^.key := s"item-${item.item}",
                    <.div(
                      ^.className := "draggable-button disabled",
                      Bootstrap.FontAwesomeIcon("arrows-v"),
                      " ",
                      s"${question.toCharacterCode(item)}/ ${item.item}",
                    ),
                  )).toVdomArray,
              )
            }
          },
          <.div(
            ^.className := "order-items-submit",
            Bootstrap.Button(Variant.primary, tpe = "button")(
              ^.disabled := !canSubmitResponse || state.isSubmitting || alreadySubmittedThisOrder,
              ^.onClick --> submitResponse(SubmissionValue.FreeTextAnswer(currentOrderString)),
              i18n("app.submit"),
            ),
          ),
          <<.ifDefined(maybeCurrentSubmissionText) { currentSubmissionText =>
            val formattedSubmission =
              if (question.isValidAnswerString(currentSubmissionText)) {
                currentSubmissionText
                  .map(question.itemFromCharacterCode)
                  .map(item => s"${question.toCharacterCode(item)}/ ${item.item}")
                  .mkString(" → ")
              } else {
                currentSubmissionText
              }
            <.div(
              ^.className := "you-submitted",
              i18n("app.you-submitted"),
              ": ",
              <.span(
                ^^.ifThen(showSubmissionCorrectness) {
                  ^.className := (if (maybeCurrentSubmission.get.isCorrectAnswer == Some(true)) "correct"
                                  else "incorrect")
                },
                formattedSubmission,
              ),
            )
          },
        )
      }

      private def onDragEndHandler(
          items: Seq[Question.OrderItems.Item],
          questionKey: String,
      ): OnDragEndHandler = { (sourceIndex, maybeDestinationIndex) =>
        if (maybeDestinationIndex.isDefined) {
          val destinationIndex = maybeDestinationIndex.get

          val newItems = {
            val resultBuilder = items.toBuffer
            resultBuilder.remove(sourceIndex)
            resultBuilder.insert(destinationIndex, items(sourceIndex))
            resultBuilder.toVector
          }

          $.modState(_.copy(orderItemsOverride = Some((questionKey, newItems)))).runNow()
        }
      }

      private def submitResponse(submissionValue: SubmissionValue)(implicit team: Team): Callback = {
        $.modState(_.copy(isSubmitting = true)) >>
          Callback {
            dispatcher
              .dispatch(AppActions.AddSubmission(teamId = team.id, submissionValue = submissionValue))
              .onComplete { _ =>
                logExceptions {
                  if (isMounted) {
                    $.modState(_.copy(isSubmitting = false)).runNow()
                  }
                }
              }
          }
      }

      private def showSubmissionForm(question: Question)(implicit quizState: QuizState): Boolean = {
        // Show the form if the question in the right state. If this is a question where teams submitted anything,
        // it makes sense to keep showing their submission (even if this particular team didn't submit anything).
        question.submissionsAreOpen(quizState.questionProgressIndex) || quizState.submissions.nonEmpty
      }

      private def makeWhitespaceVisible(s: String): String = {
        if (s.isEmpty) "<empty>"
        else if (s.trim.isEmpty) "<whitespace>"
        else s
      }

      private def toTagMods(props: js.Dictionary[js.Object]): Seq[TagMod] = {
        val scalaProps: mutable.Map[String, js.Object] = props
        for ((name, value) <- scalaProps.toVector) yield rawTagMod(name, value)
      }

      private def rawTagMod(name: String, value: js.Object): TagMod = TagMod.fn(_.addAttr(name, value))
    }
  }
}
