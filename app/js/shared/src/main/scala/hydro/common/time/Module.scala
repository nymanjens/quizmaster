package hydro.common.time

final class Module {

  implicit lazy val clock: JsClock = new JsClock
}
