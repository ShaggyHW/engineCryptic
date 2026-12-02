package org.projectx.core.net.prot.revision.rev952

import org.projectx.core.net.prot.Codec

/**
 * Opcodes and sizes for every 952 prot, straight from the client's own registration. Names are left
 * `UNKNOWN_<op>` until each is verified against this build: a major revision re-scrambles every opcode and
 * every packet layout, so nothing carried from 951 is trusted, and there are no decoders yet.
 *
 * SERVER_TICK_END is verified from a live capture: the only empty server packet that arrives once per 600 ms
 * tick, closing every tick's player and NPC info. Declaration-order carry had again pointed at a different one.
 *
 * REBUILD_REGION is verified from a live capture: the only varShort server packet that arrived on instance entry,
 * and it decodes under the 951 layout to a zone grid that ends on its last bit, holds the player's tile, and maps
 * every nearby piece of the instance's scenery onto a copied source zone.
 */
fun register952() = Codec.register(952) {
    registerRev952ServerProtStubs()
    registerRev952ClientProtStubs()
}
