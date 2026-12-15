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

import ai.badmonkey.agentspaces.spring.SpaceAgent
import grails.core.GrailsApplication
import grails.core.GrailsClass
import org.springframework.beans.factory.support.BeanRegistryAdapter
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import spock.lang.Specification

import java.time.Duration

/**
 * Verifies BeanRegistrar + GrailsAgentSpacesAutoConfiguration succeed with
 * spring.main.allow-bean-definition-overriding=false and that application seam beans replace
 * plugin defaults cleanly via @ConditionalOnMissingBean (GL-B-04, GL-Q-MNT-01).
 */
class BeanOverridingOffSpec extends Specification {

    @SpaceAgent(name = 'sample')
    static class SampleAgent {}

    @Configuration
    static class CustomDrainConfig {
        @Bean
        AgentDrain agentDrain() {
            new AgentDrain(Duration.ofSeconds(42))
        }
    }

    def 'BeanRegistrar skips already-registered beans and respects allow-bean-definition-overriding=false (GL-B-04)'() {
        given:
        def ctx = new AnnotationConfigApplicationContext()
        ctx.allowBeanDefinitionOverriding = false
        ctx.registerBean('sampleAgent', SampleAgent)

        def grailsApp = Mock(GrailsApplication)
        grailsApp.getArtefacts(AgentArtefactHandler.TYPE) >> ([new DefaultGrailsAgentClass(SampleAgent)] as GrailsClass[])
        grailsApp.getArtefacts('Controller') >> ([] as GrailsClass[])
        grailsApp.getArtefacts('TagLib') >> ([] as GrailsClass[])

        when:
        def registrar = new AgentspacesGrailsPlugin.AgentBeanRegistrar(grailsApp)
        def adapter = new BeanRegistryAdapter(ctx.defaultListableBeanFactory, ctx.environment, registrar.class)
        adapter.register(registrar)
        ctx.refresh()

        then:
        ctx.getBean('sampleAgent') instanceof SampleAgent

        cleanup:
        ctx.close()
    }

    def 'application-supplied AgentDrain replaces plugin default via @ConditionalOnMissingBean with overriding off (GL-Q-MNT-01)'() {
        given:
        def ctx = new AnnotationConfigApplicationContext()
        ctx.allowBeanDefinitionOverriding = false
        ctx.register(CustomDrainConfig, GrailsAgentSpacesAutoConfiguration)

        when:
        ctx.refresh()

        then:
        ctx.getBean(AgentDrain).drainTimeout == Duration.ofSeconds(42)
        ctx.getBean(AgentReloader) != null
        ctx.getBean(SpaceEventBridge) != null
        ctx.getBean(GrailsAgentSpacesAutoConfiguration.GrailsAgentSpacesStartupValidator) != null

        cleanup:
        ctx.close()
    }
}
