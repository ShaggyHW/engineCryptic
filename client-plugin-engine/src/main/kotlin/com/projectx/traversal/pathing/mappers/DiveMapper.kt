package com.projectx.traversal.pathing.mappers

import com.projectx.traversal.TraversalBuilder
import com.projectx.traversal.nodes.DiveNode
import com.projectx.traversal.pathing.MappingContext
import com.projectx.traversal.pathing.Step

/** A planner-placed Dive: a [DiveNode] casts it. A route with client-placed abilities walks its top-level hops instead. */
object DiveMapper {
    fun map(step: Step, builder: TraversalBuilder<*>, context: MappingContext) {
        val dive = step.expect<Step.Dive>("DiveMapper")
        builder.dive(dive.to, context.options.dive.enabled, context.reached)
    }
}
