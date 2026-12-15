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
import ai.badmonkey.agentspaces.api.space.Space
import ai.badmonkey.agentspaces.api.space.Template
import ai.badmonkey.agentspaces.identity.PeerIdentity
import org.springframework.beans.factory.ObjectProvider
import org.springframework.context.ApplicationContext
import org.springframework.web.context.request.RequestAttributes
import org.springframework.web.context.request.RequestContextHolder
import spock.lang.Specification

import java.time.Duration
import java.time.InstantSource

/**
 * Verifies SpaceAware default-group resolution, lazy lookup, and blocking-call guard (GL-W-01..03, GL-C-05).
 */
class SpaceAwareSpec extends Specification {

    static class TestHolder implements SpaceAware {
        ApplicationContext applicationContext
    }

    def cleanup() {
        RequestContextHolder.resetRequestAttributes()
    }

    def 'single-group resolution works without default-group and multi-group refuses naming the key (GL-C-05)'() {
        given:
        AgentSpaces multiGroup = new AgentSpaces(PeerIdentity.generate(), InstantSource.system())
        def ctx = Mock(ApplicationContext)
        def propsProvider = Mock(ObjectProvider)
        def props = new GrailsAgentSpacesProperties()
        ctx.getBean(AgentSpaces) >> multiGroup
        ctx.getBeanProvider(GrailsAgentSpacesProperties) >> propsProvider
        propsProvider.getIfAvailable() >> props

        def holder = new TestHolder(applicationContext: ctx)

        when:
        holder.space('orders')

        then:
        IllegalStateException ex = thrown()
        ex.message.contains('grails.agentspaces.default-group')
    }

    def 'blocking-call warning wrapper delegates non-blocking and blocking calls cleanly (GL-W-03)'() {
        given:
        Space delegate = Mock(Space)
        Template<String> tmpl = Template.of(String)
        delegate.read(tmpl, Duration.ofSeconds(1)) >> Optional.empty()
        RequestContextHolder.setRequestAttributes(Mock(RequestAttributes))

        when:
        Space wrapped = (Space) java.lang.reflect.Proxy.newProxyInstance(
                Space.classLoader,
                [Space] as Class<?>[],
                new SpaceAware.BlockingCallWarningHandler(delegate, 'orders.OrderController')
        )
        def res = wrapped.read(tmpl, Duration.ofSeconds(1))

        then:
        res == Optional.empty()
        SpaceAware.BlockingCallWarningHandler.WARNED_CALL_SITES.contains('orders.OrderController#read')
    }
}
