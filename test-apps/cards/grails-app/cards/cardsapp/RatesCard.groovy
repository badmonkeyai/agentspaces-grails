package cardsapp

import ai.badmonkey.agentspaces.connect.annotation.AssetQuery
import ai.badmonkey.agentspaces.connect.annotation.Param
import ai.badmonkey.agentspaces.grails.cards.CardSettings

/**
 * Second AssetCard declaring static reads = ['stock-on-hand'] and carrying a secret setting in
 * CardSettings (never exposed in card records, state, or logs: GL-D-06, GL-D-11, GL-Q-SEC-07, GL-Q-TST-03).
 */
class RatesCard {

    static transactional = false
    static version = '1'
    static description = 'Carrier shipping rates by zone'
    static reads = ['stock-on-hand']

    CardSettings settings

    @AssetQuery(name = 'carrier-rates', description = 'Shipping rate quotes per destination zone')
    List<Map<String, String>> quotes(@Param(value = 'zone', required = false) String zone) {
        assert settings?.string('carrier-token') != null
        String z = (zone == null || zone.isBlank()) ? 'east' : zone
        [[zone: z, carrier: 'standard', rateCents: '795']]
    }
}
