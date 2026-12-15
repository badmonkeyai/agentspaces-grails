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
import ai.badmonkey.agentspaces.api.ad.AssetCard
import ai.badmonkey.agentspaces.api.ad.ModelCard
import ai.badmonkey.agentspaces.api.space.Lease
import ai.badmonkey.agentspaces.api.space.Template
import ai.badmonkey.agentspaces.connect.AssetInvocations
import ai.badmonkey.agentspaces.connect.DataQueryClient
import ai.badmonkey.agentspaces.grails.cards.CardRegistry
import ai.badmonkey.agentspaces.grails.testing.FleetIntegration
import ai.badmonkey.agentspaces.runtime.FleetRuntime
import cardsapp.records.ClassifyRequest
import cardsapp.records.ClassifyResponse
import grails.testing.mixin.integration.Integration
import org.junit.jupiter.api.Assumptions
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.ApplicationContext
import spock.lang.Specification

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.TimeUnit

/**
 * Cross-language and multi-peer interoperability proofs for Grails cards (GL-Q-INT-04):
 * - Groovy/Java peer querying StockCard via DataQueryClient & AssetInvocations over loopback TCP
 * - Java peer invoking ClassifierModelCard over model-requests via loopback TCP
 * - Python peer (agentspaces-python) querying StockCard & invoking reserve over loopback TCP
 */
@Integration
class CardInteropSpec extends Specification implements FleetIntegration {

    @Autowired
    ApplicationContext applicationContext

    @Autowired
    AgentSpaces agentSpaces

    @Autowired
    CardRegistry cardRegistry

    def cleanup() {
        closeFleetPeers()
    }

    private void ensureSeedStockAndActiveCards() {
        StockItem.withNewTransaction {
            if (!StockItem.findBySku('INTEROP-1')) {
                new StockItem(sku: 'INTEROP-1', warehouse: 'interop-east', qty: 30).save(failOnError: true, flush: true)
            }
            if (!StockItem.findBySku('INTEROP-2')) {
                new StockItem(sku: 'INTEROP-2', warehouse: 'interop-west', qty: 25).save(failOnError: true, flush: true)
            }
        }
        awaitCondition(Duration.ofSeconds(15), 'stock and sku-classifier active') {
            def states = cardRegistry.states()
            states['stock']?.state == 'active' && states['sku-classifier']?.state == 'active'
        }
    }

    def 'Groovy and Java remote TCP peers call Grails AssetCard (DataQuery + AssetInvocation) and ModelCard (GL-Q-INT-04)'() {
        given:
        ensureSeedStockAndActiveCards()
        FleetRuntime remotePeer = startSecondPeer(applicationContext, 'inventory')
        def gRemote = remotePeer.spaces().group('inventory')

        when: 'remote peer discovers stock-on-hand AssetCard and sku-classifier ModelCard over TCP'
        AssetCard stockAd = null
        ModelCard modelAd = null
        awaitCondition(Duration.ofSeconds(15), 'remote TCP peer discovered stock-on-hand and sku-classifier') {
            def assets = gRemote.discovery().find(AssetCard) { it.asset() == 'stock-on-hand' }
            def models = gRemote.discovery().find(ModelCard) { it.name() == 'sku-classifier' }
            if (!assets.isEmpty() && !models.isEmpty()) {
                stockAd = assets[0]
                modelAd = models[0]
                return true
            }
            false
        }

        and: 'remote peer runs DataQuery and AssetInvocation reserve over TCP'
        def queryClient = new DataQueryClient(gRemote.space('data'), 'groovy-console', Set.of(stockAd.issuer()))
        def fetched = queryClient.fetch('stock-on-hand', [warehouse: 'interop-east'], Duration.ofSeconds(10)).orElseThrow()
        def invokeRes = AssetInvocations.invoke(gRemote.space('data'), stockAd, 'reserve',
                [sku: 'INTEROP-1', qty: '4'], Duration.ofSeconds(10)).get(10, TimeUnit.SECONDS)

        then:
        fetched.result().rows().any { it['sku'] == 'INTEROP-1' }
        invokeRes.ok()
        invokeRes.result()['remaining'] == '26'
        StockItem.withNewSession { StockItem.findBySku('INTEROP-1')?.qty == 26 }

        when: 'remote Java peer calls ClassifierModelCard over model-requests space'
        def reqSpace = gRemote.space('model-requests')
        reqSpace.write(new ClassifyRequest('java-tcp-7', 'small fragile box'), Lease.of(Duration.ofMinutes(2)))
        ClassifyResponse resp = awaitEntry(reqSpace, ClassifyResponse, Duration.ofSeconds(10)) {
            it.requestId() == 'java-tcp-7'
        }

        then:
        resp == new ClassifyResponse('java-tcp-7', 'parcel')
    }

    def 'Python peer queries Grails StockCard via DataQueryClient and invokes reserve over TCP (GL-Q-INT-04)'() {
        given: 'monorepo agentspaces-python venv is available'
        Path repoRoot = Path.of(System.getProperty('user.dir')).toAbsolutePath().normalize().parent.parent.parent
        Path pyDir = repoRoot.resolve('agentspaces-python')
        Path pyBin = pyDir.resolve('.venv/bin/python')
        Assumptions.assumeTrue(Files.isExecutable(pyBin), "Skipping Python interop: ${pyBin} not present")

        ensureSeedStockAndActiveCards()
        String seed = seedAddressOf(applicationContext)
        String[] hostPort = seed.split(':')
        String host = hostPort[0]
        int port = Integer.parseInt(hostPort[1])

        String pyScript = """
import json, sys, time
sys.path.insert(0, ${quotePy(pyDir.toString())})
from agentspaces.identity import Identity, group_id_from_founding
from agentspaces.peer import Peer
from agentspaces.capabilities.connect import DataQueryClient, asset_cards, invoke

peer = Peer(Identity.generate(), group_id_from_founding(b"inventory-cards-v1"))
peer.connect(${quotePy(host)}, ${port})
try:
    peer.pull_ads()
    card = None
    deadline = time.monotonic() + 15.0
    while time.monotonic() < deadline:
        cards = [c for c in asset_cards(peer) if c.get("asset") == "stock-on-hand"]
        if cards:
            card = cards[0]
            break
        peer.pull_ads()
        time.sleep(0.2)
    assert card is not None, f"Python peer did not discover stock-on-hand AssetCard; ads={list(peer.ads.keys())}"

    client = DataQueryClient(peer, "py-analyst", trusted_connectors={card["issuer"]})
    fetched = client.fetch("stock-on-hand", {"warehouse": "interop-west"}, timeout="10s")
    rows = fetched.values()
    assert any(r.get("sku") == "INTEROP-2" for r in rows), f"Missing INTEROP-2 in {rows}"

    res = invoke(client.space, card, "reserve", {"sku": "INTEROP-2", "qty": "3"}, timeout="10s")
    assert res.ok, f"Python reserve failed: {res}"
    print("PYTHON_CARD_INTEROP_OK:" + json.dumps(res.result))
finally:
    peer.close()
"""

        when: 'Python peer executes over loopback TCP'
        Process proc = new ProcessBuilder(pyBin.toString(), '-u', '-c', pyScript)
                .redirectErrorStream(true)
                .start()
        boolean finished = proc.waitFor(30, TimeUnit.SECONDS)
        String output = new String(proc.inputStream.readAllBytes(), StandardCharsets.UTF_8)
        if (!finished) {
            proc.destroyForcibly()
        }

        then: 'Python peer queried StockCard, invoked reserve, and Hibernate 7 StockItem decremented'
        assert finished : "Python peer timed out:\n${output}"
        assert proc.exitValue() == 0 : "Python peer exited ${proc.exitValue()}:\n${output}"
        output.contains('PYTHON_CARD_INTEROP_OK:')
        output.contains('"remaining": "22"') || output.contains('"remaining":"22"')
        StockItem.withNewSession { StockItem.findBySku('INTEROP-2')?.qty == 22 }
    }

    private static String quotePy(String s) {
        '"' + s.replace('\\', '\\\\').replace('"', '\\"') + '"'
    }
}
