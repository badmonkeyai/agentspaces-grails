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
package orders

import ai.badmonkey.agentspaces.agent.AgentSpaces
import ai.badmonkey.agentspaces.api.space.Template
import ai.badmonkey.agentspaces.grails.AgentDrain
import ai.badmonkey.agentspaces.grails.AgentspacesStatusCommand
import ai.badmonkey.agentspaces.grails.SpaceEventBridge
import ai.badmonkey.agentspaces.grails.testing.FleetIntegration
import ai.badmonkey.agentspaces.runtime.FleetRuntime
import grails.testing.mixin.integration.Integration
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.ConfigurableApplicationContext
import spock.lang.Specification

import java.nio.charset.StandardCharsets
import java.time.Duration

/**
 * Verifies idle traffic parity, status latency, and runtime overhead budgets
 * (GL-Q-REL-05, GL-Q-PRF-01, GL-Q-PRF-02, GL-Q-PRF-03).
 */
@Integration
class ParityAndPerfSpec extends Specification implements FleetIntegration {

    @Autowired
    ConfigurableApplicationContext applicationContext

    @Autowired
    AgentSpaces agentSpaces

    @Autowired
    SpaceEventBridge spaceEventBridge

    @Autowired
    AgentDrain agentDrain

    def cleanup() {
        closeFleetPeers()
    }

    def 'ParitySpec: Grails 9 plugin adds zero idle space entries beyond configured subscriptions (GL-Q-REL-05, GL-Q-PRF-01)'() {
        given: 'a peer joined alongside the Grails 9 peer for baseline comparison'
        FleetRuntime plainPeer = startSecondPeer(applicationContext, 'orders')
        def gGrails = agentSpaces.group('orders')
        def gPlain = plainPeer.spaces().group('orders')

        // Wait for initial anti-entropy convergence before measuring the idle window
        awaitCondition(Duration.ofSeconds(10), 'plain peer converged with Grails peer') {
            gPlain.space('orders').readAllEntries(Template.of(Object), 1000).size() ==
                    gGrails.space('orders').readAllEntries(Template.of(Object), 1000).size()
        }

        int beforeOrders = gGrails.space('orders').readAllEntries(Template.of(Object), 1000).size()
        int beforeShipments = gGrails.space('shipments').readAllEntries(Template.of(Object), 1000).size()
        int beforeInvoices = gGrails.space('invoices').readAllEntries(Template.of(Object), 1000).size()
        int plainBeforeOrders = gPlain.space('orders').readAllEntries(Template.of(Object), 1000).size()

        when: 'both peers stay idle for 2 seconds'
        Thread.sleep(2000L)

        then: 'zero extra space writes occur on either peer and SpaceEventBridge holds exactly 1 subscription'
        spaceEventBridge.activeSubscriptionCount() == 1
        gGrails.space('orders').readAllEntries(Template.of(Object), 1000).size() == beforeOrders
        gGrails.space('shipments').readAllEntries(Template.of(Object), 1000).size() == beforeShipments
        gGrails.space('invoices').readAllEntries(Template.of(Object), 1000).size() == beforeInvoices
        gPlain.space('orders').readAllEntries(Template.of(Object), 1000).size() == plainBeforeOrders
    }

    def 'StatusTimingSpec: agentspaces-status answers well within 3s on a joined peer (GL-Q-PRF-03)'() {
        when:
        long startNanos = System.nanoTime()
        def out = new ByteArrayOutputStream()
        boolean ok = AgentspacesStatusCommand.execute(applicationContext, ['--json', '--timeout', '10s'], new PrintStream(out, true, StandardCharsets.UTF_8))
        long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L
        println "StatusTimingSpec: agentspaces-status answered in ${elapsedMs} ms"

        then:
        ok
        elapsedMs < 3_000L
    }

    def 'StartupBenchSpec: plugin overhead stays compact in idle heap and bean footprint (GL-Q-PRF-02)'() {
        when:
        Runtime rt = Runtime.runtime
        System.gc()
        long usedMb = (rt.totalMemory() - rt.freeMemory()) / (1024L * 1024L)
        int boundCount = agentDrain.boundAgents().size()
        println "StartupBenchSpec: idle heap=${usedMb} MiB, boundAgents=${boundCount}, activeSubscriptions=${spaceEventBridge.activeSubscriptionCount()}"

        then:
        boundCount >= 2
        usedMb > 0
        usedMb < 512L
    }
}
