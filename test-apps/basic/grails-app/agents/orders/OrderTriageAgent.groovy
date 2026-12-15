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

import ai.badmonkey.agentspaces.agent.annotation.SpaceTake
import ai.badmonkey.agentspaces.spring.SpaceAgent
import orders.records.TriageRequest
import orders.records.TriageResult

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Agent artefact intentionally carrying NO {@code @Transactional} annotation to prove
 * {@code AgentTransactionalTransformation} supplies a Hibernate 7 GORM session & transaction
 * automatically, loads lazy associations, and rolls back cleanly on exceptions (GL-P-01, GL-P-02).
 */
@SpaceAgent(name = 'order-triage', description = 'Triages orders inside an automatic GORM transaction')
class OrderTriageAgent {

    final Set<String> failFirstAttemptFor = ConcurrentHashMap.newKeySet()
    final Map<String, AtomicInteger> attemptsByOrder = new ConcurrentHashMap<>()

    @SpaceTake(space = 'triage', lease = '2s', resultSpace = 'triage-results', resultLease = '5m')
    TriageResult triage(TriageRequest req) {
        int attempt = attemptsByOrder.computeIfAbsent(req.orderId()) { new AtomicInteger() }.incrementAndGet()

        OrderRecord rec = OrderRecord.findByOrderId(req.orderId())
        int lazyCount = 0
        if (rec != null) {
            // Exercises lazy Hibernate 7 collection loading inside the reaction's GORM session (GL-P-01)
            lazyCount = rec.items ? rec.items.size() : 0
            rec.status = "TRIAGED-${attempt}"
            rec.save(failOnError: true, flush: true)
        } else {
            rec = new OrderRecord(orderId: req.orderId(), status: "TRIAGED-${attempt}")
            rec.save(failOnError: true, flush: true)
        }

        if (failFirstAttemptFor.remove(req.orderId())) {
            throw new IllegalStateException("simulated failure for ${req.orderId()} on attempt ${attempt}")
        }

        new TriageResult(req.orderId(), lazyCount, attempt)
    }
}
