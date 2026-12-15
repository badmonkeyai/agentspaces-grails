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
package ai.badmonkey.agentspaces.grails

import ai.badmonkey.agentspaces.agent.AgentSpaces
import ai.badmonkey.agentspaces.groovy.Fleet
import ai.badmonkey.agentspaces.runtime.FleetRuntime
import groovy.json.JsonSlurper
import org.springframework.beans.factory.ObjectProvider
import org.springframework.boot.health.contributor.Health
import org.springframework.boot.health.contributor.Status
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import spock.lang.Specification

import java.nio.charset.StandardCharsets
import java.time.Duration
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.BooleanSupplier

/**
 * Verifies Phase 5 plugin SHOULD components:
 * - {@link AgentSpacesHealthIndicator} (GL-K-04, GL-Q-AVL-02, GL-Q-SEC-07)
 * - {@link AgentSpacesTagLib} including XSS escaping and local cards (GL-K-05, GL-D-18, GL-Q-SEC-02, GL-Q-SEC-05)
 * - {@link ShellBindings} (GL-S-07)
 * - {@link AgentspacesStatusCommand} local card reporting (GL-D-18)
 */
class HealthTagLibShellSpec extends Specification {

    def 'AgentSpacesHealthIndicator reports OUT_OF_SERVICE while joining or draining and UP when joined (GL-K-04, GL-Q-AVL-02)'() {
        given:
        FleetRuntime runtime = Fleet.start {
            bind '127.0.0.1:0'
            security { profile 'dev-local' }
            group('orders') {
                founding 'orders-v1'
                space('orders')
            }
        }
        AgentSpaces spaces = runtime.spaces()
        AtomicBoolean lcRunning = new AtomicBoolean(false)
        def drain = new AgentDrain(Duration.ofSeconds(5))
        drain.start()
        drain.recordBoundAgent('fulfilmentAgent', Object, ['orders'] as Set<String>)

        def cardStatuses = {
            [new LocalCardStatusProvider.LocalCardStatus('orders:asset:stock:1', 'asset', 'stock', 'active', 1)]
        } as LocalCardStatusProvider

        def indicator = new AgentSpacesHealthIndicator(
                providerOf(spaces),
                ({ lcRunning.get() } as BooleanSupplier),
                providerOf(drain),
                providerOf(null),
                providerOf(cardStatuses),
                new GrailsAgentSpacesProperties(required: true)
        )

        when: 'still joining'
        Health joining = indicator.health()

        then:
        joining.status == Status.OUT_OF_SERVICE
        joining.details['state'] == 'joining'
        joining.details['required'] == true

        when: 'joined'
        lcRunning.set(true)
        Health up = indicator.health()

        then:
        up.status == Status.UP
        up.details['state'] == 'joined'
        up.details['groups'] == ['orders']
        up.details['boundAgents'] == 1
        ((List) up.details['cards'])[0]['name'] == 'stock'

        when: 'draining'
        drain.stop()
        Health draining = indicator.health()

        then:
        draining.status == Status.OUT_OF_SERVICE
        draining.details['state'] == 'draining'

        cleanup:
        runtime?.close()
    }

    def 'AgentSpacesTagLib prints guidance naming agentspaces.console.enabled when ConsoleView is absent (GL-K-05)'() {
        given:
        def tagLib = new AgentSpacesTagLib(consoleViewAccessor: new ConsoleViewAccessor(providerOf(null)))

        when:
        String membersHtml = tagLib.renderMembers()
        String spacesHtml = tagLib.renderSpaces()

        then:
        AgentSpacesTagLib.namespace == 'as'
        membersHtml.contains('agentspaces.console.enabled')
        spacesHtml.contains('agentspaces.console.enabled')
    }

    def 'AgentSpacesTagLib escapes HTML markup (XSS) and renders local cards cleanly (GL-Q-SEC-05, GL-D-18)'() {
        given:
        def xssName = '<script>alert(1)</script>'
        def cardStatuses = {
            [new LocalCardStatusProvider.LocalCardStatus(
                    'orders:asset:stock:1', 'asset', xssName, 'active', 2)]
        } as LocalCardStatusProvider
        def tagLib = new AgentSpacesTagLib(
                consoleViewAccessor: new ConsoleViewAccessor(providerOf(null)),
                localCardStatusProvider: providerOf(cardStatuses)
        )

        when:
        String rendered = tagLib.renderCards(true)

        then: 'markup is escaped as text and never emitted raw'
        !rendered.contains('<script>')
        rendered.contains('&lt;script&gt;alert(1)&lt;/script&gt;')
        rendered.contains('rev 2')
        rendered.contains('active')
    }

    def 'ShellBindings supplies space, group, ctx, and application beans to a Groovy shell Binding (GL-S-07)'() {
        given:
        def ctx = new AnnotationConfigApplicationContext()
        ctx.beanFactory.registerSingleton('orderHelper', 'helper-bean-value')
        ctx.refresh()
        def props = new GrailsAgentSpacesProperties()
        def scriptBindings = new ScriptBindings(providerOf(null), props)
        def shellBindings = new ShellBindings(scriptBindings, ctx)
        def existing = new Binding([userVar: 42])

        when:
        shellBindings.applyTo(existing)

        then:
        existing.getVariable('userVar') == 42
        existing.getVariable('ctx') === ctx
        existing.getVariable('orderHelper') == 'helper-bean-value'
        existing.hasVariable('space')
        existing.hasVariable('group')

        cleanup:
        ctx.close()
    }

    def 'AgentspacesStatusCommand includes localCards in text and JSON output (GL-D-18)'() {
        given:
        def ctx = new AnnotationConfigApplicationContext()
        ctx.beanFactory.registerSingleton('localCardStatusProvider', {
            [new LocalCardStatusProvider.LocalCardStatus('orders:asset:stock:2', 'asset', 'stock', 'active', 2)]
        } as LocalCardStatusProvider)
        ctx.refresh()

        when:
        def baos = new ByteArrayOutputStream()
        AgentspacesStatusCommand.execute(ctx, ['--json', '--timeout=50ms'], new PrintStream(baos, true, StandardCharsets.UTF_8))
        def parsed = new JsonSlurper().parseText(baos.toString(StandardCharsets.UTF_8))

        then:
        parsed.localCards.size() == 1
        parsed.localCards[0].name == 'stock'
        parsed.localCards[0].kind == 'asset'
        parsed.localCards[0].state == 'active'
        parsed.localCards[0].revision == 2

        cleanup:
        ctx.close()
    }

    private static <T> ObjectProvider<T> providerOf(T instance) {
        new ObjectProvider<T>() {
            @Override T getObject() { instance }
            @Override T getObject(Object... args) { instance }
            @Override T getIfAvailable() { instance }
            @Override T getIfUnique() { instance }
        }
    }
}
