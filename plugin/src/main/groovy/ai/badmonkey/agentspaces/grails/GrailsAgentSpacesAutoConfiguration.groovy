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

import ai.badmonkey.agentspaces.agent.AgentBinder
import ai.badmonkey.agentspaces.agent.AgentSpaces
import ai.badmonkey.agentspaces.agent.annotation.BidFunction
import ai.badmonkey.agentspaces.agent.annotation.ProvidesCapability
import ai.badmonkey.agentspaces.agent.annotation.SpaceNotify
import ai.badmonkey.agentspaces.agent.annotation.SpaceTake
import ai.badmonkey.agentspaces.console.ConsoleView
import ai.badmonkey.agentspaces.spring.AgentSpacesAutoConfiguration
import ai.badmonkey.agentspaces.spring.AgentSpacesBeanPostProcessor
import ai.badmonkey.agentspaces.spring.AgentSpacesLifecycle
import ai.badmonkey.agentspaces.spring.AgentSpacesProperties
import grails.events.bus.EventBus
import grails.util.GrailsUtil
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.beans.BeansException
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.config.BeanDefinition
import org.springframework.beans.factory.config.BeanFactoryPostProcessor
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory
import org.springframework.beans.factory.support.AbstractBeanDefinition
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.env.ConfigurableEnvironment
import org.springframework.core.env.Environment

import java.lang.reflect.Method

/**
 * Spring Boot 4.2 auto-configuration for the AgentSpaces Grails 9 plugin
 * (GL-B-03, GL-B-04, GL-C-02, GL-K-02, GL-K-03, GL-Q-MNT-01, GL-Q-MNT-02).
 *
 * <p>Every bean is guarded by {@link ConditionalOnMissingBean} so application beans replace defaults
 * cleanly even with {@code spring.main.allow-bean-definition-overriding=false}.
 */
@AutoConfiguration(before = AgentSpacesAutoConfiguration)
@EnableConfigurationProperties(GrailsAgentSpacesProperties)
class GrailsAgentSpacesAutoConfiguration {

    private static final Logger LOG = LoggerFactory.getLogger(GrailsAgentSpacesAutoConfiguration)

    /**
     * Marks every {@code *Agent} artefact bean definition with {@code AUTOWIRE_BY_NAME} so agents
     * receive Grails-style property injection (including GORM's {@code transactionManager}) just
     * like Grails services (§3.3, GL-P-01), and ensures annotated agents and services are eagerly
     * initialized ({@code lazyInit = false}) so verb bindings start immediately even when no
     * controller injects them (GL-A-08, GL-K-01).
     */
    @Bean
    static BeanFactoryPostProcessor agentArtefactAutowireByNamePostProcessor() {
        return new BeanFactoryPostProcessor() {
            @Override
            void postProcessBeanFactory(ConfigurableListableBeanFactory beanFactory) throws BeansException {
                ClassLoader cl = beanFactory.beanClassLoader ?: GrailsAgentSpacesAutoConfiguration.classLoader
                for (String name : beanFactory.beanDefinitionNames) {
                    BeanDefinition bd = beanFactory.getBeanDefinition(name)
                    if (!(bd instanceof AbstractBeanDefinition)) {
                        continue
                    }
                    String className = bd.beanClassName
                    if (className == null) {
                        continue
                    }
                    AbstractBeanDefinition abd = (AbstractBeanDefinition) bd
                    if (AgentArtefactHandler.isAgentClassName(className)) {
                        abd.setAutowireMode(AbstractBeanDefinition.AUTOWIRE_BY_NAME)
                        abd.setLazyInit(false)
                    } else if (className.endsWith('Service') && abd.isLazyInit()) {
                        try {
                            Class<?> cls = Class.forName(className, false, cl)
                            if (AgentBinder.isAgentType(cls) || AgentBinder.hasBindings(cls)) {
                                abd.setLazyInit(false)
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
        }
    }

    /**
     * When {@code grails.agentspaces.agents.enabled=false}, substitutes a no-op
     * {@link AgentSpacesBeanPostProcessor} so annotated artefacts stay unbound while the peer,
     * spaces, and events bridge remain active (GL-K-03).
     */
    @Bean
    @ConditionalOnMissingBean(AgentSpacesBeanPostProcessor)
    @ConditionalOnProperty(prefix = 'grails.agentspaces.agents', name = 'enabled', havingValue = 'false')
    static AgentSpacesBeanPostProcessor disabledAgentsBeanPostProcessor(
            ObjectProvider<AgentSpaces> spaces,
            ObjectProvider<AgentSpacesProperties> props) {
        new AgentSpacesBeanPostProcessor({ spaces.getObject() }, {
            AgentSpacesProperties p = props.getIfAvailable()
            p == null ? Collections.emptyList() : p.groups.collect { it.name }
        }) {
            @Override
            Object postProcessAfterInitialization(Object bean, String beanName) {
                bean
            }
        }
    }

    /**
     * When {@code grails.agentspaces.agents.enabled=true} (default), enrolls annotated beans via
     * {@link AgentSpaces#bind(Object)} and tracks every returned {@link AgentBinder.Bound} handle
     * in {@link AgentDrain} so shutdown unbinds all agents before {@code PeerNode} closes (GL-K-02).
     */
    @Bean
    @ConditionalOnMissingBean(AgentSpacesBeanPostProcessor)
    @ConditionalOnProperty(prefix = 'grails.agentspaces.agents', name = 'enabled', havingValue = 'true', matchIfMissing = true)
    static AgentSpacesBeanPostProcessor trackingAgentsBeanPostProcessor(
            ObjectProvider<AgentSpaces> spaces,
            ObjectProvider<AgentSpacesProperties> props,
            ObjectProvider<AgentDrain> drainProvider) {
        new AgentSpacesBeanPostProcessor({ spaces.getObject() }, {
            AgentSpacesProperties p = props.getIfAvailable()
            p == null ? Collections.emptyList() : p.groups.collect { it.name }
        }) {
            @Override
            Object postProcessAfterInitialization(Object bean, String beanName) {
                Class<?> type = bean.getClass()
                boolean enrolls = AgentBinder.isAgentType(type) || AgentBinder.hasBindings(type) ||
                        type.isAnnotationPresent(ProvidesCapability)
                if (!enrolls) {
                    return bean
                }
                AgentSpaces facade = spaces.getObject()
                Set<String> refSpaces = referencedSpacesOf(type)
                try {
                    List<AgentBinder.Bound> handles = facade.bind(bean)
                    AgentDrain drain = drainProvider.getIfAvailable()
                    if (drain != null) {
                        drain.track(handles)
                        drain.recordBoundAgent(beanName, type, refSpaces)
                    }
                    LOG.info("Bound AgentSpaces artefact '{}' ({}) on spaces {}", beanName, type.simpleName, refSpaces)
                } catch (IllegalArgumentException | IllegalStateException e) {
                    if (refSpaces.isEmpty()) {
                        throw new IllegalStateException("bean '${beanName}' could not be enrolled: ${e.message}", e)
                    }
                    AgentSpacesProperties p = props.getIfAvailable()
                    List<String> groupNames = p == null ? Collections.emptyList() : p.groups.collect { it.name }
                    throw new IllegalStateException(
                            "bean '${beanName}' references spaces ${refSpaces} but no configured group registers them all (${e.message}); groups: ${groupNames}", e)
                }
                bean
            }
        }
    }

    private static Set<String> referencedSpacesOf(Class<?> type) {
        Set<String> out = new LinkedHashSet<>()
        for (Method m : type.methods) {
            SpaceTake take = m.getAnnotation(SpaceTake)
            if (take != null) {
                if (!take.space().isBlank()) out.add(take.space())
                if (!take.resultSpace().isBlank()) out.add(take.resultSpace())
            }
            SpaceNotify notify = m.getAnnotation(SpaceNotify)
            if (notify != null && !notify.space().isBlank()) {
                out.add(notify.space())
            }
            BidFunction bid = m.getAnnotation(BidFunction)
            if (bid != null && !bid.space().isBlank()) {
                out.add(bid.space())
            }
        }
        out
    }

    /**
     * Validates unknown keys under {@code grails.agentspaces.*} and logs the startup banner
     * (GL-C-02, GL-Q-MNT-02).
     */
    @Bean
    @ConditionalOnMissingBean
    GrailsAgentSpacesStartupValidator grailsAgentSpacesStartupValidator(
            Environment env,
            GrailsAgentSpacesProperties grailsProps,
            ObjectProvider<AgentSpacesProperties> starterProps) {
        if (env instanceof ConfigurableEnvironment) {
            GrailsAgentSpacesProperties.validateEnvironment((ConfigurableEnvironment) env)
        }
        String grailsVer = GrailsUtil.grailsVersion ?: '9.0.0-M1'
        AgentspacesGrailsPlugin.requireGrails9(grailsVer)
        AgentSpacesProperties sp = starterProps.getIfAvailable()
        String profile = env.getProperty('agentspaces.security.profile', 'mtls')
        List<String> groups = sp == null ? Collections.emptyList() : sp.groups.collect { it.name }
        String starterVer = AgentSpaces.class.package?.implementationVersion ?: '0.8.0'
        LOG.info("AgentSpaces Grails plugin active: starter={}, grails={}, groovy={}, profile={}, groups={}, agentsEnabled={}",
                starterVer, grailsVer, GroovySystem.version, profile, groups, grailsProps.agents.enabled)
        new GrailsAgentSpacesStartupValidator(starterVer, grailsVer, GroovySystem.version, profile, groups)
    }

    @Bean
    @ConditionalOnMissingBean
    AgentDrain agentDrain(GrailsAgentSpacesProperties props) {
        new AgentDrain(props.drainTimeout)
    }

    @Bean
    @ConditionalOnMissingBean
    AgentReloader agentReloader(ObjectProvider<AgentSpaces> spaces,
                                AgentDrain drain,
                                ConfigurableApplicationContext context) {
        new AgentReloader(spaces, drain, context)
    }

    @Bean
    @ConditionalOnMissingBean
    SpaceEventBridge spaceEventBridge(ObjectProvider<AgentSpaces> spaces,
                                      ObjectProvider<EventBus> eventBus,
                                      GrailsAgentSpacesProperties props) {
        new SpaceEventBridge(spaces, eventBus, props)
    }

    @Bean
    @ConditionalOnMissingBean
    ScriptBindings scriptBindings(ObjectProvider<AgentSpaces> spaces,
                                  GrailsAgentSpacesProperties props) {
        new ScriptBindings(spaces, props)
    }

    @Bean
    @ConditionalOnMissingBean
    ShellBindings shellBindings(ScriptBindings scriptBindings,
                                ConfigurableApplicationContext context) {
        new ShellBindings(scriptBindings, context)
    }

    @Bean
    @ConditionalOnMissingBean
    ConsoleViewAccessor consoleViewAccessor(ObjectProvider<ConsoleView> consoleView) {
        new ConsoleViewAccessor(consoleView)
    }

    /**
     * Isolated nested configuration so apps without {@code spring-boot-health} on the classpath
     * never load {@link AgentSpacesHealthIndicator} during bean method introspection (GL-K-04).
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = 'org.springframework.boot.health.contributor.HealthIndicator')
    static class HealthConfiguration {

        @Bean(name = 'agentspacesHealthIndicator')
        @ConditionalOnMissingBean(AgentSpacesHealthIndicator)
        AgentSpacesHealthIndicator agentspacesHealthIndicator(
                ObjectProvider<AgentSpaces> spaces,
                ObjectProvider<AgentSpacesLifecycle> lifecycle,
                ObjectProvider<AgentDrain> drain,
                ObjectProvider<ConsoleView> consoleView,
                ObjectProvider<LocalCardStatusProvider> cardStatusProvider,
                GrailsAgentSpacesProperties props) {
            new AgentSpacesHealthIndicator(spaces, lifecycle, drain, consoleView, cardStatusProvider, props)
        }
    }

    /**
     * Records startup facts for diagnostics and {@code StartupLogSpec} (GL-Q-MNT-02).
     */
    static final class GrailsAgentSpacesStartupValidator {
        final String starterVersion
        final String grailsVersion
        final String groovyVersion
        final String profile
        final List<String> groups

        GrailsAgentSpacesStartupValidator(String starterVersion, String grailsVersion,
                                          String groovyVersion, String profile, List<String> groups) {
            this.starterVersion = starterVersion
            this.grailsVersion = grailsVersion
            this.groovyVersion = groovyVersion
            this.profile = profile
            this.groups = List.copyOf(groups)
        }
    }
}
