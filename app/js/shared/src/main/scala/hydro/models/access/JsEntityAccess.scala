package hydro.models.access

import hydro.common.Listenable
import hydro.models.modification.EntityModification
import hydro.models.modification.EntityType
import hydro.models.Entity

import scala.collection.immutable.Seq
import scala.concurrent.Future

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

    /** Called when remote modifications have been applied to the data backing `newQuery()`. */
    def modificationsAddedOrPendingStateChanged(modifications: Seq[EntityModification]): Unit
  }
}
