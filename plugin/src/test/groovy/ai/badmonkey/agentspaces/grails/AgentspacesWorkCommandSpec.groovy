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
import ai.badmonkey.agentspaces.common.id.GroupId
import ai.badmonkey.agentspaces.identity.PeerIdentity
import ai.badmonkey.agentspaces.spring.AgentSpacesBeanPostProcessor
import org.apache.grails.core.cli.ApplicationContextCommandRegistry
import org.apache.grails.core.cli.ExecutionContext
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.core.env.MapPropertySource
import spock.lang.Specification

import java.time.Duration
import java.time.InstantSource
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Verifies AgentspacesWorkCommand discovery & lifecycle, AgentDrain unbinding, and
 * grails.agentspaces.agents.enabled=false (GL-K-01 to GL-K-03).
 */
class AgentspacesWorkCommandSpec extends Specification {

    def 'ApplicationContextCommandRegistry discovers agentspaces-work via META-INF/grails-cli.factories (GL-K-01)'() {
        when:
        def cmd = ApplicationContextCommandRegistry.instance.findCommand('agentspaces-work')

        then:
        cmd instanceof AgentspacesWorkCommand
        cmd.name == 'agentspaces-work'
        cmd.description.contains('worker')
    }

    def 'AgentspacesWorkCommand waits for join and unblocks cleanly on stop signal (GL-K-01)'() {
        given:
        def ctx = new AnnotationConfigApplicationContext()
        def spaces = new AgentSpaces(PeerIdentity.generate(), InstantSource.system())
        spaces.register('orders', GroupId.of('orders'), null, null).space('orders', Mock(ai.badmonkey.agentspaces.api.space.Space))
        def drain = new AgentDrain(Duration.ofSeconds(2))
        drain.recordBoundAgent('fulfilmentAgent', Object, Set.of('orders'))
        ctx.beanFactory.registerSingleton('agentSpaces', spaces)
        ctx.beanFactory.registerSingleton('agentDrain', drain)
        ctx.refresh()

        def stopSignal = new CountDownLatch(1)
        def cmd = new AgentspacesWorkCommand(Duration.ofSeconds(5), stopSignal)
        cmd.applicationContext = ctx

        def exec = Executors.newSingleThreadExecutor()

        when:
        def future = exec.submit({ cmd.handle(new ExecutionContext()) } as java.util.concurrent.Callable<Boolean>)
        Thread.sleep(150L)
        stopSignal.countDown()

        then:
        future.get(5, TimeUnit.SECONDS) == true

        cleanup:
        exec.shutdownNow()
        ctx.close()
    }

    def 'AgentDrain closes all tracked AgentBinder.Bound handles on stop within drain-timeout (GL-K-02)'() {
        given:
        AtomicInteger closed = new AtomicInteger()
        AutoCloseable h1 = { closed.incrementAndGet() } as AutoCloseable
        AutoCloseable h2 = { closed.incrementAndGet() } as AutoCloseable
        def drain = new AgentDrain(Duration.ofSeconds(3))
        drain.start()
        drain.track([h1, h2])

        expect:
        drain.trackedCount() == 2
        !drain.isDraining()

        when:
        drain.stop()

        then:
        closed.get() == 2
        drain.trackedCount() == 0
        drain.isDraining()
        !drain.isRunning()
    }

    def 'grails.agentspaces.agents.enabled=false registers no-op post-processor keeping beans unbound (GL-K-03)'() {
        given:
        def ctx = new AnnotationConfigApplicationContext()
        ctx.environment.propertySources.addFirst(new MapPropertySource('test', [
                'grails.agentspaces.agents.enabled': false
        ]))
        ctx.register(GrailsAgentSpacesAutoConfiguration)
        ctx.refresh()

        when:
        AgentSpacesBeanPostProcessor bpp = ctx.getBean(AgentSpacesBeanPostProcessor)
        def dummy = new Object()

        then: 'no-op post-processor returns bean untouched without requiring AgentSpaces.bind'
        bpp.postProcessAfterInitialization(dummy, 'dummy').is(dummy)

        cleanup:
        ctx.close()
    }
}
