package com.projectx.script.api

/**
 * Banks by their area. Most areas are a 3×3 box centred on the bank tile, so the centroid resolves back to that tile.
 * Scripts index these by ordinal: append, never reorder.
 */
enum class BankLocation(val area: Area, val canUseDiscOfReturning: Boolean) {
    HAVENHYTHE(Area.Rectangular(3470, 1543, 3477, 1547, 0), true),
    BURTHORPE(Area.Rectangular(2886, 3533, 2890, 3538, 0), true),
    TAVERLY(Area.Rectangular(2875, 3415, 2877, 3419, 0), true),
    DRAYNOR(Area.Rectangular(3092, 3240, 3096, 3246, 0), true),
    VARROCK_WEST(Area.Rectangular(3182, 3433, 3189, 3446, 0), true),
    VARROCK_EAST(Area.Rectangular(3250, 3420, 3257, 3423, 0), true),
    AL_KHARID(Area.Rectangular(3268, 3164, 3272, 3168, 0), true),
    MENAPHOSGE(Area.Rectangular(3233, 2759, 3238, 2763, 0), true),
    ARDOUGNE_NORTH(Area.Rectangular(2612, 3332, 2621, 3335, 0), true),
    KELDAGRIM(Area.Rectangular(2834, 10207, 2841, 10211, 1), true),
    GOBIEBANK(Area.Rectangular(4374, 781, 4380, 786, 0), true),
    MAX_GUILD(Area.Rectangular(2274, 3311, 2278, 3312, 1), true),

    /** The chest's east side is walled: centred on its west approach tile. */
    YETI_TOWN(Area.Rectangular(5032, 9640, 5034, 9642, 0), false),
    LUMBRIDGE_CASTLE(Area.Rectangular(3207, 3217, 3210, 3220, 2), true),
    EDGEVILLE(Area.Rectangular(3091, 3488, 3097, 3499, 0), true),
    FALADOR_WEST(Area.Rectangular(2943, 3368, 2947, 3371, 0), true),
    CATHERBY(Area.Rectangular(2795, 3437, 2797, 3442, 0), true),
    PRIFDDINAS_LODESTONE(Area.Rectangular(2199, 3363, 2206, 3370, 1), true),
}
