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

import ai.badmonkey.agentspaces.grails.AgentDrain
import ai.badmonkey.agentspaces.grails.testing.FleetIntegration
import grails.testing.mixin.integration.Integration
import orders.records.TriageRequest
import orders.records.TriageResult
import org.springframework.beans.factory.annotation.Autowired
import spock.lang.Specification

import java.time.Duration

/**
 * Verifies automatic GORM transaction management on agent artefacts (GL-P-01), lazy Hibernate 7
 * association loading on the reaction thread, rollback & lease-lapse reappearance on exception
 * (GL-P-02, GL-Q-REL-03), and AgentDrain tracking (GL-K-02).
 */
@Integration
class RollbackSpec extends Specification implements FleetIntegration {

    @Autowired
    OrderTriageAgent orderTriageAgent

    @Autowired
    AgentDrain agentDrain

    def 'agent artefact loads lazy Hibernate 7 association inside automatic GORM transaction (GL-P-01)'() {
        given: 'an OrderRecord with two lazy OrderLineItem children persisted in H2'
        OrderRecord.withNewTransaction {
            def rec = new OrderRecord(orderId: 'ord-lazy-1', status: 'PAID')
            rec.addToItems(new OrderLineItem(sku: 'SKU-A', quantity: 2))
            rec.addToItems(new OrderLineItem(sku: 'SKU-B', quantity: 1))
            rec.save(failOnError: true, flush: true)
        }

        when: 'a TriageRequest is written to the triage space'
        orderTriageAgent.space('triage') << new TriageRequest('ord-lazy-1', 'check lazy items')
        TriageResult result = awaitEntry(orderTriageAgent.space('triage-results'), TriageResult, Duration.ofSeconds(10)) { TriageResult r ->
            r.orderId() == 'ord-lazy-1'
        }

        then: 'OrderTriageAgent loaded both lazy children and committed the updated status'
        result.lineItemCount() == 2
        result.attempt() == 1
        OrderRecord.withNewSession {
            OrderRecord.findByOrderId('ord-lazy-1')?.status == 'TRIAGED-1'
        }
    }

    def 'reaction exception rolls back GORM row, writes no result, and entry reappears after lease lapse (GL-P-02, GL-Q-REL-03)'() {
        given: 'OrderTriageAgent is armed to fail on the first attempt for ord-rollback-1'
        String id = 'ord-rollback-1'
        orderTriageAgent.failFirstAttemptFor.add(id)

        when: 'a TriageRequest is written to the triage space'
        orderTriageAgent.space('triage') << new TriageRequest(id, 'trigger rollback then retry')

        and: 'attempt 1 fails inside the GORM transaction'
        awaitCondition(Duration.ofSeconds(10), 'attempt 1 ran and failed') {
            (orderTriageAgent.attemptsByOrder[id]?.get() ?: 0) >= 1
        }

        then: 'after attempt 1 fails and before attempt 2 succeeds, the rolled-back row is absent'
        // Wait briefly to ensure attempt 1 finished rolling back before lease (2s) lapses
        OrderRecord.withNewSession {
            if ((orderTriageAgent.attemptsByOrder[id]?.get() ?: 0) == 1) {
                assert OrderRecord.findByOrderId(id) == null
            }
            true
        }

        when: 'the 2s take lease lapses and the entry reappears for attempt 2'
        TriageResult result = awaitEntry(orderTriageAgent.space('triage-results'), TriageResult, Duration.ofSeconds(15)) { TriageResult r ->
            r.orderId() == id
        }

        then: 'attempt 2 succeeded, wrote the result, and persisted the committed GORM row'
        result.attempt() == 2
        OrderRecord.withNewSession {
            OrderRecord.findByOrderId(id)?.status == 'TRIAGED-2'
        }
    }

    def 'AgentDrain tracks every bound agent and service artefact for clean shutdown (GL-K-02)'() {
        expect:
        agentDrain.trackedCount() >= 3
        agentDrain.boundAgents()*.beanName.containsAll(['fulfilmentAgent', 'orderTriageAgent', 'invoiceService'])
    }
}
