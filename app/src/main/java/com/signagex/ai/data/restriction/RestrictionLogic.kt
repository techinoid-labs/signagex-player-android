package com.signagex.ai.data.restriction

import com.signagex.ai.domain.model.campaign.Restriction

/**
 * How a campaign's or item's rules combine. Each rule carries a `logic_operator` joining it to
 * the one before it (backend campaign-restriction-player.formatter.ts): absent or AND, OR, or
 * NOT (a "don't play when" rule; negated by the leaf evaluation and joined with AND).
 *
 * AND binds tighter than OR, the usual reading and the Linux player's: A AND B OR C is
 * (A AND B) OR C. Consecutive AND-joined rules form a group, each OR starts a new one, and the
 * content may play when any group passes. The first rule's operator is ignored: nothing
 * precedes it. Every rule used to be ANDed, so an OR condition withheld content it should play.
 */
object RestrictionLogic {

    /** The AND groups, in order; an empty list gives no groups. */
    fun groups(restrictions: List<Restriction>): List<List<Restriction>> {
        if (restrictions.isEmpty()) return emptyList()
        val groups = mutableListOf<List<Restriction>>()
        var current = mutableListOf<Restriction>()
        restrictions.forEachIndexed { index, restriction ->
            if (index > 0 && joinsWithOr(restriction)) {
                groups += current
                current = mutableListOf()
            }
            current += restriction
        }
        groups += current
        return groups
    }

    /** True when some group has every rule passing. Rules are evaluated lazily, in order. */
    fun passes(restrictions: List<Restriction>, evaluate: (Restriction) -> Boolean): Boolean =
        groups(restrictions).any { group -> group.all(evaluate) }

    private fun joinsWithOr(restriction: Restriction): Boolean =
        restriction.logic_operator?.trim()?.equals("OR", ignoreCase = true) == true
}
