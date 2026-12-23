package hydro.flux.react.uielements

import hydro.common.I18n
import hydro.common.JsLoggingUtils.logExceptions
import hydro.flux.react.HydroReactComponent
import hydro.flux.react.uielements.Bootstrap.Size
import hydro.flux.react.uielements.Bootstrap.Variant
import hydro.flux.stores.ApplicationIsOnlineStore
import japgolly.scalajs.react._
import japgolly.scalajs.react.vdom.html_<^._

final class ApplicationDisconnectedIcon(implicit
    applicationIsOnlineStore: ApplicationIsOnlineStore,
    i18n: I18n,
) extends HydroReactComponent {

  // **************** API ****************//
  def apply(): VdomElement = {
    component(Props(asBanner = false))
  }

  def banner(): VdomElement = {
    component(Props(asBanner = true))
  }

  // **************** Implementation of HydroReactComponent methods ****************//
  override protected val config = ComponentConfig(backendConstructor = new Backend(_), initialState = State())
    .withStateStoresDependency(
      applicationIsOnlineStore,
      _.copy(isDisconnected = !applicationIsOnlineStore.state.isOnline),
    )

  // **************** Implementation of HydroReactComponent types ****************//
  protected case class Props(asBanner: Boolean)
  protected case class State(isDisconnected: Boolean = false)

  protected class Backend($ : BackendScope[Props, State]) extends BackendBase($) {

    override def render(props: Props, state: State): VdomElement = logExceptions {
      (state.isDisconnected, props.asBanner) match {
        case (true, true) =>
          <.div(
            ^.className := "connection-lost-banner alert alert-warning",
            ^.role := "alert",
            <.span(
              ^.className := "connection-lost-message",
              Bootstrap.FontAwesomeIcon("exclamation-triangle"),
              " ",
              i18n("app.connection-lost-reconnecting"),
            ),
            Bootstrap.Button(Variant.warning, Size.sm)(
              ^.className := "reconnect-button",
              ^.onClick --> Callback(applicationIsOnlineStore.reconnectNow()),
              Bootstrap.FontAwesomeIcon("refresh"),
              " ",
              i18n("app.reconnect"),
            ),
          )
        case (true, false) =>
          Bootstrap.NavbarBrand()(
            Bootstrap.FontAwesomeIcon("chain-broken")(^.title := i18n("app.offline"))
          )
        case (false, _) =>
          <.span()
      }
    }
  }
}
