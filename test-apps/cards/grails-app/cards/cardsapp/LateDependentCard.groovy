package cardsapp

import ai.badmonkey.agentspaces.connect.annotation.AssetQuery

/**
 * AssetCard whose {@code static reads} depends on a remote upstream asset published
 * after startup by another peer over TCP (GL-Q-REL-09).
 */
class LateDependentCard {

    static description = 'Derived card that waits for a remote TCP upstream asset before publishing'
    static reads = ['late-upstream-asset']

    @AssetQuery(name = 'late-derived', description = 'Derived metric published once late-upstream-asset arrives')
    List<Map<String, String>> summary() {
        [[status: 'ready', upstream: 'late-upstream-asset']]
    }
}
