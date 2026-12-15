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
import ai.badmonkey.agentspaces.grails.AgentDrain
import ai.badmonkey.agentspaces.grails.AgentspacesWorkCommand
import org.springframework.boot.WebApplicationType
import org.springframework.context.ConfigurableApplicationContext
import spock.lang.Specification

import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Verifies standalone non-web worker boot (GL-K-01), clean drain on context close (GL-K-02),
 * and web/peer-only mode with grails.agentspaces.agents.enabled=false (GL-K-03).
 */
class QuickStartAndWorkerSpec extends Specification {

    def 'AgentspacesWorkCommand boots non-web worker context, tracks bound agents, and drains on close (GL-K-01, GL-K-02)'() {
        given:
        ConfigurableApplicationContext ctx = AgentspacesWorkCommand.startWorkerContext(
                Application,
                [
                        'grails.env'        : 'test',
                        'dataSource.url'    : 'jdbc:h2:mem:workerTestDb;DB_CLOSE_DELAY=-1',
                        'agentspaces.groups[0].name'       : 'orders',
                        'agentspaces.groups[0].founding'   : 'orders-worker-test-v1',
                        'agentspaces.groups[0].spaces[0].name': 'orders',
                        'agentspaces.groups[0].spaces[1].name': 'shipments',
                        'agentspaces.groups[0].spaces[2].name': 'invoices',
                        'agentspaces.groups[0].spaces[3].name': 'triage',
                        'agentspaces.groups[0].spaces[4].name': 'triage-results'
                ]
        )
        def signal = new CountDownLatch(1)
        def exec = Executors.newSingleThreadExecutor()

        when:
        def drain = ctx.getBean(AgentDrain)
        def spaces = ctx.getBean(AgentSpaces)
        def future = exec.submit({ AgentspacesWorkCommand.runWorker(ctx, Duration.ofSeconds(10), signal) } as java.util.concurrent.Callable<Boolean>)
        Thread.sleep(200L)
        signal.countDown()

        then:
        future.get(10, TimeUnit.SECONDS) == true
        spaces.groupNames().contains('orders')
        drain.trackedCount() >= 3
        drain.boundAgents()*.beanName.containsAll(['fulfilmentAgent', 'orderTriageAgent', 'invoiceService'])

        when: 'context closes'
        ctx.close()

        then: 'AgentDrain ran and unbound all tracked handles'
        drain.isDraining()
        drain.trackedCount() == 0

        cleanup:
        exec.shutdownNow()
        if (ctx?.isActive()) ctx.close()
    }

    def 'grails.agentspaces.agents.enabled=false holds a peer and spaces without binding agents (GL-K-03)'() {
        given:
        // Grails DataSource shutdown deregisters JDBC drivers from DriverManager in the same JVM
        java.sql.DriverManager.registerDriver((java.sql.Driver) Class.forName('org.h2.Driver').getDeclaredConstructor().newInstance())
        ConfigurableApplicationContext ctx = AgentspacesWorkCommand.startWorkerContext(
                Application,
                [
                        'grails.env'                       : 'test',
                        'grails.agentspaces.agents.enabled': false,
                        'dataSource.url'                   : 'jdbc:h2:mem:disabledAgentsDb;DB_CLOSE_DELAY=-1'
                ]
        )

        when:
        def drain = ctx.getBean(AgentDrain)
        def spaces = ctx.getBean(AgentSpaces)

        then:
        spaces.groupNames().contains('orders')
        drain.trackedCount() == 0
        drain.boundAgents().isEmpty()

        cleanup:
        ctx?.close()
    }
}
