package app.models.access

import app.api.ScalaJsApi.GetInitialDataResponse
import app.api.ScalaJsApiClient
import app.models.user.User
import hydro.common.time.Clock
import hydro.models.access.HydroPushSocketClientFactory
import hydro.models.access.JsEntityAccess
import hydro.models.access.JsEntityAccessImpl

final class Module(implicit
    user: User,
    clock: Clock,
    scalaJsApiClient: ScalaJsApiClient,
    getInitialDataResponse: GetInitialDataResponse,
) {

  implicit val hydroPushSocketClientFactory: HydroPushSocketClientFactory =
    new HydroPushSocketClientFactory()

  implicit val entityAccess: JsEntityAccess = {
    val entityAccess = new JsEntityAccessImpl()
    entityAccess.startCheckingForModifiedEntityUpdates()
    entityAccess
  }
}
