package hydro.models.access

import hydro.models.modification.EntityType
import hydro.models.Entity

trait JsEntityAccess extends EntityAccess {

  // **************** Getters ****************//
  override def newQuery[E <: Entity: EntityType](): DbResultSet.Async[E]

  // **************** Other ****************//
  def registerListener(listener: JsEntityAccess.Listener): Unit
  def deregisterListener(listener: JsEntityAccess.Listener): Unit
  private[access] def startCheckingForModifiedEntityUpdates(): Unit
}

object JsEntityAccess {

  trait Listener {

    /** Called when one or more entity types have been updated from the server. */
    def entityTypesChanged(entityTypes: Set[EntityType.any]): Unit
  }
}
