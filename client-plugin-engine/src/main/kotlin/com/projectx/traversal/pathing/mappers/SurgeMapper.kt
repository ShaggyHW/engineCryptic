package com.projectx.traversal.pathing.mappers

import com.projectx.traversal.TraversalBuilder
import com.projectx.traversal.nodes.SurgeNode
import com.projectx.traversal.pathing.MappingContext
import com.projectx.traversal.pathing.Step

/** A planner-placed Surge: a [SurgeNode] casts it. A route with client-placed abilities walks its top-level hops instead. */
object SurgeMapper {
    fun map(step: Step, builder: TraversalBuilder<*>, context: MappingContext) {
        val surge = step.expect<Step.Surge>("SurgeMapper")
        builder.surge(surge.from, surge.to, context.options.surge.enabled, context.reached)
    }
}
