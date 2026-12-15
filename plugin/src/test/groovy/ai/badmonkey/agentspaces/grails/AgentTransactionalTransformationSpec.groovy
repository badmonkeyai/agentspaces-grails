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

import org.codehaus.groovy.control.CompilerConfiguration
import spock.lang.Specification

/**
 * Verifies AgentTransactionalTransformation applies GORM @Transactional to verb methods in
 * grails-app/agents/*Agent.groovy and honors all opt-outs (GL-P-01, GL-P-03).
 */
class AgentTransactionalTransformationSpec extends Specification {

    def 'verb methods on grails-app/agents/*Agent.groovy get GORM transactional wrapper automatically (GL-P-01)'() {
        given:
        GroovyClassLoader gcl = new GroovyClassLoader(Thread.currentThread().contextClassLoader, new CompilerConfiguration())

        when:
        Class<?> clazz = gcl.parseClass('''
            package test.orders
            import ai.badmonkey.agentspaces.agent.annotation.SpaceTake
            import ai.badmonkey.agentspaces.spring.SpaceAgent

            @SpaceAgent(name = 'auto-tx')
            class AutoTxAgent {
                @SpaceTake(space = 'orders', lease = '60s')
                String process(String s) { s }

                String plainHelper(String s) { s }
            }
        ''', 'grails-app/agents/test/orders/AutoTxAgent.groovy')

        then:
        clazz.declaredMethods.any { it.name == '$tt__process' }
        !clazz.declaredMethods.any { it.name == '$tt__plainHelper' }
        clazz.declaredMethods.any { it.name == 'setTransactionManager' }
    }

    def 'static transactional = false opts out the entire agent class (GL-P-03)'() {
        given:
        GroovyClassLoader gcl = new GroovyClassLoader(Thread.currentThread().contextClassLoader, new CompilerConfiguration())

        when:
        Class<?> clazz = gcl.parseClass('''
            package test.orders
            import ai.badmonkey.agentspaces.agent.annotation.SpaceTake

            class OptOutAgent {
                static transactional = false

                @SpaceTake(space = 'orders', lease = '60s')
                String process(String s) { s }
            }
        ''', 'grails-app/agents/test/orders/OptOutAgent.groovy')

        then:
        !clazz.declaredMethods.any { it.name == '$tt__process' }
    }

    def '@NotTransactional opts out one method while @ReadOnly and default verb methods stay transactional (GL-P-03)'() {
        given:
        GroovyClassLoader gcl = new GroovyClassLoader(Thread.currentThread().contextClassLoader, new CompilerConfiguration())

        when:
        Class<?> clazz = gcl.parseClass('''
            package test.orders
            import ai.badmonkey.agentspaces.agent.annotation.SpaceNotify
            import ai.badmonkey.agentspaces.agent.annotation.SpaceTake
            import grails.gorm.transactions.NotTransactional
            import grails.gorm.transactions.ReadOnly

            class MixedTxAgent {
                @SpaceTake(space = 'orders', lease = '60s')
                String mutate(String s) { s }

                @NotTransactional
                @SpaceNotify(space = 'orders')
                void observe(String s) {}

                @ReadOnly
                @SpaceNotify(space = 'orders')
                void inspect(String s) {}
            }
        ''', 'grails-app/agents/test/orders/MixedTxAgent.groovy')

        then:
        clazz.declaredMethods.any { it.name == '$tt__mutate' }
        !clazz.declaredMethods.any { it.name == '$tt__observe' }
        clazz.declaredMethods.any { it.name == '$tt__inspect' }
    }

    def 'non-agent sources outside grails-app/agents are untouched'() {
        given:
        GroovyClassLoader gcl = new GroovyClassLoader(Thread.currentThread().contextClassLoader, new CompilerConfiguration())

        when:
        Class<?> clazz = gcl.parseClass('''
            package test.orders
            import ai.badmonkey.agentspaces.agent.annotation.SpaceTake

            class PlainBeanAgent {
                @SpaceTake(space = 'orders', lease = '60s')
                String handle(String s) { s }
            }
        ''', 'src/main/groovy/test/orders/PlainBeanAgent.groovy')

        then:
        !clazz.declaredMethods.any { it.name == '$tt__handle' }
    }
}
