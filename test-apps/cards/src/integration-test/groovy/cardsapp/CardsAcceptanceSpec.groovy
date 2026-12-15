/*
 * Copyright 2026 Bad Monkey, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package cardsapp

import ai.badmonkey.agentspaces.agent.AgentSpaces
import ai.badmonkey.agentspaces.api.ad.AppCard
import ai.badmonkey.agentspaces.api.ad.AssetCard
import ai.badmonkey.agentspaces.api.ad.ModelCard
import ai.badmonkey.agentspaces.connect.ConnectorBinder
import ai.badmonkey.agentspaces.connect.ConnectorRuntime
import ai.badmonkey.agentspaces.connect.DataQueryClient
import ai.badmonkey.agentspaces.connect.annotation.AssetQuery
import ai.badmonkey.agentspaces.connect.annotation.AssetSource
import ai.badmonkey.agentspaces.grails.cards.CardClient
import ai.badmonkey.agentspaces.grails.cards.CardRegistry
import ai.badmonkey.agentspaces.grails.testing.FleetIntegration
import ai.badmonkey.agentspaces.runtime.FleetRuntime
import cardsapp.records.ClassifyRequest
import cardsapp.records.ClassifyResponse
import grails.testing.mixin.integration.Integration
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.context.ApplicationContext
import spock.lang.Specification

import java.time.Duration
import java.time.InstantSource

/**
 * Full Phase 4 acceptance suite (SRAD §7.3 Acts 1 to 5 + CardOrderTcpTest + CardAttributionSpec):
 * - Act 1: GORM-backed StockCard DataQuery + reserve AssetInvocation via CardClient & remote TCP peer
 * - Act 2: ClassifierModelCard predict over model-requests + StockBoardController AppCard at /apps/stock-board/
 * - Act 3: static reads publish order + CardAttributionSpec (two cards in one group) + TCP provider failover (GL-Q-REL-08)
 * - Act 4: revision-swap reload (v1 -> v2) and broken reload rollback (GL-D-09)
 * - Act 5: reference card plugin (agentspaces-grails-cards-examples) + sentinel secret non-leak scan (GL-D-14, GL-Q-SEC-07)
 */
@Integration
class CardsAcceptanceSpec extends Specification implements FleetIntegration {

    private static final String SENTINEL = 'SENTINEL_CARRIER_TOKEN_445566'

    @Autowired
    ApplicationContext applicationContext

    @Autowired
    AgentSpaces agentSpaces

    @Autowired
    CardRegistry cardRegistry

    @Autowired
    StockCard stockCard

    @Autowired
    RatesCard ratesCard

    @Autowired
    @Qualifier('stockOnHandCard')
    CardClient stockOnHandCard

    @Autowired
    @Qualifier('carrierRatesCard')
    CardClient carrierRatesCard

    @Autowired
    @Qualifier('csvRowsCard')
    CardClient csvRowsCard

    @Autowired
    @Qualifier('skuClassifierCard')
    CardClient skuClassifierCard

    def cleanup() {
        closeFleetPeers()
    }

    @AssetSource(name = 'remote-quote-src', description = 'Remote quote test provider')
    static class RemoteQuoteProvider {
        final String tag
        RemoteQuoteProvider(String tag) { this.tag = tag }

        @AssetQuery(name = 'remote-quote', description = 'Remote quote')
        List<Map<String, String>> quote() {
            [[provider: tag, quote: '1234']]
        }
    }

    @AssetSource(name = 'late-upstream-src', description = 'Late remote upstream test provider')
    static class LateUpstreamProvider {
        @AssetQuery(name = 'late-upstream-asset', description = 'Late upstream asset advertised over TCP')
        List<Map<String, String>> upstream() {
            [[source: 'remote-peer', status: 'live']]
        }
    }

    def 'Act 1 & Act 2: GORM StockCard query/reserve, ModelCard predict, and AppCard URL work end-to-end'() {
        given: 'Hibernate 7 StockItem rows seeded and cards active'
        StockItem.withNewTransaction {
            if (!StockItem.findBySku('SKU-1')) {
                new StockItem(sku: 'SKU-1', warehouse: 'east', qty: 20).save(failOnError: true, flush: true)
            }
            if (!StockItem.findBySku('SKU-2')) {
                new StockItem(sku: 'SKU-2', warehouse: 'west', qty: 10).save(failOnError: true, flush: true)
            }
        }
        awaitCondition(Duration.ofSeconds(15), 'stock, rates, sku-classifier, and stock-board cards active') {
            def states = cardRegistry.states()
            states['stock']?.state == 'active' &&
                    states['rates']?.state == 'active' &&
                    states['sku-classifier']?.state == 'active' &&
                    states['stock-board']?.state == 'active'
        }

        expect: 'CardSettings injected into StockCard'
        stockCard.settings.list('warehouses') == ['east', 'west']

        when: 'stock-on-hand is queried via CardClient and reserve operation is invoked'
        def fetched = stockOnHandCard.read([warehouse: 'east'], Duration.ofSeconds(10))
        def invoked = stockOnHandCard.invoke('reserve', [sku: 'SKU-1', qty: '3'], Duration.ofSeconds(10))

        then: 'DataQuery returns east warehouse rows and reserve decrements Hibernate 7 StockItem'
        fetched.result().asset() == 'stock-on-hand'
        fetched.result().rows().any { it['sku'] == 'SKU-1' }
        invoked.ok()
        invoked.result()['remaining'] == '17'
        StockItem.withNewSession { StockItem.findBySku('SKU-1')?.qty == 17 }

        when: 'Act 2: ModelCard predict is called via CardClient'
        ClassifyResponse resp = skuClassifierCard.predict(
                new ClassifyRequest('req-42', 'heavy industrial crate'),
                ClassifyResponse,
                Duration.ofSeconds(10))

        then: 'ModelCard returns correlated ClassifyResponse'
        resp == new ClassifyResponse('req-42', 'freight')

        and: 'AppCard is advertised with /apps/stock-board/ URL'
        def appCards = agentSpaces.group('inventory').discovery().find(AppCard) { it.name() == 'stock-board' }
        appCards.size() == 1
        appCards[0].kind() == 'peer'
        appCards[0].url().endsWith('/apps/stock-board/')
    }

    def 'Act 3: publish order, CardAttributionSpec (two cards), and TCP provider failover (GL-D-06, GL-Q-TST-03, GL-Q-REL-08)'() {
        given:
        awaitCondition(Duration.ofSeconds(15), 'stock and rates active') {
            cardRegistry.states()['stock']?.state == 'active' &&
                    cardRegistry.states()['rates']?.state == 'active'
        }

        expect: 'stock published before rates due to static reads = [stock-on-hand] (GL-D-06)'
        cardRegistry.publishOrder().indexOf('stock') < cardRegistry.publishOrder().indexOf('rates')

        when: 'both AssetCards in the same group are queried (CardAttributionSpec GL-Q-TST-03)'
        def stockRes = stockOnHandCard.read([:], Duration.ofSeconds(10))
        def ratesRes = carrierRatesCard.read([zone: 'west'], Duration.ofSeconds(10))
        def allAds = agentSpaces.group('inventory').discovery().find(AssetCard) { true }

        then: 'each card advertisement and answer carries its own logical asset name'
        stockRes.result().asset() == 'stock-on-hand'
        ratesRes.result().asset() == 'carrier-rates'
        ratesRes.result().rows()[0]['zone'] == 'west'
        allAds.any { it.asset() == 'stock-on-hand' }
        allAds.any { it.asset() == 'carrier-rates' }

        when: 'TCP provider failover (GL-Q-REL-08): peer A advertises remote-quote, then stops, then peer B replaces it'
        def remoteClient = new CardClient('remote-quote', 'inventory', null,
                applicationContext.getBeanProvider(AgentSpaces),
                applicationContext.getBeanProvider(ai.badmonkey.agentspaces.grails.GrailsAgentSpacesProperties))

        FleetRuntime peerA = startSecondPeer(applicationContext, 'inventory')
        def gA = peerA.spaces().group('inventory')
        def rtA = new ConnectorRuntime(gA.space('data'), gA.discovery(), peerA.identity(),
                'remote-a', ConnectorBinder.bind(new RemoteQuoteProvider('peer-A')),
                ai.badmonkey.agentspaces.common.id.GroupId.of('inventory'), InstantSource.system(), Duration.ofSeconds(2))
        rtA.start()

        awaitCondition(Duration.ofSeconds(10), 'remote-quote advertised by peer A') {
            !agentSpaces.group('inventory').discovery().find(AssetCard) { it.asset() == 'remote-quote' }.isEmpty()
        }
        def resA = remoteClient.read([:], Duration.ofSeconds(10))

        then:
        resA.result().rows()[0]['provider'] == 'peer-A'

        when: 'peer A stops and peer B advertises remote-quote'
        rtA.close()
        peerA.close()

        FleetRuntime peerB = startSecondPeer(applicationContext, 'inventory')
        def gB = peerB.spaces().group('inventory')
        def rtB = new ConnectorRuntime(gB.space('data'), gB.discovery(), peerB.identity(),
                'remote-b', ConnectorBinder.bind(new RemoteQuoteProvider('peer-B')),
                ai.badmonkey.agentspaces.common.id.GroupId.of('inventory'), InstantSource.system(), Duration.ofSeconds(2))
        rtB.start()

        then: 'CardClient resolves peer B automatically within 10s with nothing restarted (GL-Q-REL-08)'
        awaitCondition(Duration.ofSeconds(10), 'remote-quote served by peer B') {
            try {
                def r = remoteClient.read([:], Duration.ofSeconds(3))
                r.result().rows().any { it['provider'] == 'peer-B' }
            } catch (Throwable ignored) {
                false
            }
        }

        cleanup:
        try { rtB?.close() } catch (Throwable ignored) {}
    }

    def 'Act 4 & Act 5: revision-swap reload, reference card plugin, and zero secret leak (GL-D-09, GL-D-14, GL-Q-SEC-07)'() {
        given:
        awaitCondition(Duration.ofSeconds(15), 'all cards including card-plugin cards active') {
            def states = cardRegistry.states()
            states['stock']?.state == 'active' &&
                    states['csv-asset']?.state == 'active' &&
                    states['table-profile']?.state == 'active'
        }

        when: 'Act 4: reload stock card with a valid new instance, then attempt a broken reload'
        boolean goodReload = cardRegistry.reloadCard('stock', new StockCard(settings: stockCard.settings))
        int revAfterGood = cardRegistry.states()['stock'].revision
        boolean badReload = cardRegistry.reloadCard('stock', new Object())
        int revAfterBad = cardRegistry.states()['stock'].revision

        then: 'good reload bumped revision and broken reload preserved previous active revision (GL-D-09)'
        goodReload
        revAfterGood == 2
        !badReload
        revAfterBad == 2
        cardRegistry.states()['stock'].state == 'active'

        when: 'Act 5: query csv-rows card contributed by agentspaces-grails-cards-examples plugin (GL-D-14)'
        def csvFetched = csvRowsCard.read([filter: 'east'], Duration.ofSeconds(10))

        then:
        csvFetched.result().asset() == 'csv-rows'
        csvFetched.result().rows().size() == 2

        and: 'sentinel carrier-token never appears in any advertised card, registry state, or CardSettings.toString() (GL-Q-SEC-07)'
        def discovery = agentSpaces.group('inventory').discovery()
        String allCardText = (
                discovery.find(AssetCard) { true }.toString() +
                discovery.find(ModelCard) { true }.toString() +
                discovery.find(AppCard) { true }.toString() +
                cardRegistry.states().toString() +
                ratesCard.settings.toString()
        )
        !allCardText.contains(SENTINEL)
    }

    def 'CardOrderTcpTest: late remote upstream over TCP unblocks waiting dependent card (GL-Q-REL-09)'() {
        given: 'late-dependent card is waiting for late-upstream-asset without blocking other cards'
        awaitCondition(Duration.ofSeconds(10), 'late-dependent waiting for late-upstream-asset') {
            cardRegistry.states()['late-dependent']?.state == 'waiting for late-upstream-asset'
        }
        assert agentSpaces.group('inventory').discovery().find(AssetCard) { it.asset() == 'late-derived' }.isEmpty()

        when: 'a second peer joins over TCP and advertises late-upstream-asset'
        FleetRuntime upstreamPeer = startSecondPeer(applicationContext, 'inventory')
        def gUp = upstreamPeer.spaces().group('inventory')
        def rtUp = new ConnectorRuntime(gUp.space('data'), gUp.discovery(), upstreamPeer.identity(),
                'late-upstream', ConnectorBinder.bind(new LateUpstreamProvider()),
                ai.badmonkey.agentspaces.common.id.GroupId.of('inventory'), InstantSource.system(), Duration.ofSeconds(2))
        rtUp.start()

        then: 'late-dependent transitions to active automatically and serves queries (GL-Q-REL-09)'
        awaitCondition(Duration.ofSeconds(15), 'late-dependent becomes active after remote upstream arrives') {
            cardRegistry.states()['late-dependent']?.state == 'active'
        }
        def lateClient = new CardClient('late-derived', 'inventory', null,
                applicationContext.getBeanProvider(AgentSpaces),
                applicationContext.getBeanProvider(ai.badmonkey.agentspaces.grails.GrailsAgentSpacesProperties))
        def res = lateClient.read([:], Duration.ofSeconds(10))
        res.result().asset() == 'late-derived'
        res.result().rows()[0]['status'] == 'ready'

        cleanup:
        try { rtUp?.close() } catch (Throwable ignored) {}
    }
}
