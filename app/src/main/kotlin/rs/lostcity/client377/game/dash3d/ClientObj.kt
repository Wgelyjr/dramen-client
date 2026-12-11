package rs.lostcity.client377.game.dash3d

import rs.lostcity.client377.game.config.ObjType

/**
 * Port of `dash3d/ClientObj.ts`: a ground item in a `groundObj` tile list;
 * the model is resolved per frame from the object config (so a model that
 * arrives late still shows up).
 */
class ClientObj(val id: Int, var count: Int) : ModelSource() {
    override fun getTempModel(): Model? = ObjType.list(id).getModelLit(count)
}
