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

import ai.badmonkey.agentspaces.api.space.EntryHandle
import ai.badmonkey.agentspaces.api.space.Lease
import ai.badmonkey.agentspaces.api.space.Space
import ai.badmonkey.agentspaces.groovy.Where
import org.codehaus.groovy.control.CompilationFailedException
import org.codehaus.groovy.control.CompilerConfiguration
import spock.lang.Specification

/**
 * Verifies Groovy 6.0.x runtime compatibility with agentspaces-groovy 0.8.0 (GL-B-07, GL-W-04)
 * and compile-time verb annotation checks (GL-A-10).
 */
class Groovy6RuntimeSpec extends Specification {

    def 'runtime runs on Groovy 6 managed by grails-bom (GL-B-07)'() {
        expect:
        GroovySystem.version.startsWith('6.')
    }

    def 'agentspaces-groovy extension module << operator and Where work on Groovy 6.0.1 indy (GL-B-07, GL-W-04)'() {
        given:
        Space space = Mock(Space)
        EntryHandle handle = Mock(EntryHandle)
        def payload = [orderId: 'ord-1']

        when:
        def written = (space << payload)

        then:
        1 * space.write(payload, _ as Lease) >> handle
        written.is(space)

        and:
        Where.eq('PAID') != null
    }

    def 'compile-time AST check rejects invalid @SpaceTake where field on dynamic Grails agent (GL-A-10)'() {
        given:
        String src = '''
            package test.orders
            import ai.badmonkey.agentspaces.spring.SpaceAgent
            import ai.badmonkey.agentspaces.agent.annotation.SpaceTake

            record SampleOrder(String orderId, String status) {}

            @SpaceAgent(name = 'bad-where')
            class BadWhereAgent {
                @SpaceTake(space = 'orders', where = 'nonexistent=1')
                void handle(SampleOrder o) {}
            }
        '''
        GroovyClassLoader gcl = new GroovyClassLoader(Thread.currentThread().contextClassLoader, new CompilerConfiguration())

        when:
        gcl.parseClass(src, 'grails-app/agents/test/orders/BadWhereAgent.groovy')

        then:
        CompilationFailedException ex = thrown()
        ex.message.contains("has no component 'nonexistent'")
    }

    def 'compile-time AST check rejects invalid duration and @Memoized on verb method (GL-A-10)'() {
        given:
        GroovyClassLoader gcl = new GroovyClassLoader(Thread.currentThread().contextClassLoader, new CompilerConfiguration())

        when:
        gcl.parseClass('''
            package test.orders
            import ai.badmonkey.agentspaces.agent.annotation.SpaceTake

            class BadDurationAgent {
                @SpaceTake(space = 'orders', lease = 'forever-ish')
                void handle(String s) {}
            }
        ''', 'grails-app/agents/test/orders/BadDurationAgent.groovy')

        then:
        CompilationFailedException ex1 = thrown()
        ex1.message.contains('@SpaceTake.lease')

        when:
        gcl.parseClass('''
            package test.orders
            import ai.badmonkey.agentspaces.agent.annotation.SpaceTake
            import groovy.transform.Memoized

            class BadMemoizedAgent {
                @Memoized
                @SpaceTake(space = 'orders')
                String handle(String s) { s }
            }
        ''', 'grails-app/agents/test/orders/BadMemoizedAgent.groovy')

        then:
        CompilationFailedException ex2 = thrown()
        ex2.message.contains('@Memoized cannot sit on a verb method')
    }

    def 'compile-time AST check rejects non-String @Ballot return type and accepts valid agent (GL-A-10)'() {
        given:
        GroovyClassLoader gcl = new GroovyClassLoader(Thread.currentThread().contextClassLoader, new CompilerConfiguration())

        when:
        gcl.parseClass('''
            package test.orders
            import ai.badmonkey.agentspaces.agent.annotation.Ballot

            class BadBallotAgent {
                @Ballot(space = 'votes')
                int vote(String topic) { 1 }
            }
        ''', 'grails-app/agents/test/orders/BadBallotAgent.groovy')

        then:
        CompilationFailedException ex = thrown()
        ex.message.contains('a @Ballot method returns the chosen option as a String')

        when:
        gcl.parseClass('''
            package test.orders
            import ai.badmonkey.agentspaces.spring.SpaceAgent
            import ai.badmonkey.agentspaces.agent.annotation.SpaceTake

            record ValidOrder(String orderId, String status) {}

            @SpaceAgent(name = 'good')
            class GoodAgent {
                @SpaceTake(space = 'orders', where = 'status=PAID', lease = '30s')
                void handle(ValidOrder o) {}
            }
        ''', 'grails-app/agents/test/orders/GoodAgent.groovy')
        Class<?> valid = gcl.loadClass('test.orders.GoodAgent')

        then:
        valid.name == 'test.orders.GoodAgent'
    }
}
