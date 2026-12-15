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
package ai.badmonkey.agentspaces.grails.cards

import ai.badmonkey.agentspaces.agent.AgentSpaces
import ai.badmonkey.agentspaces.grails.GrailsAgentSpacesAutoConfiguration
import ai.badmonkey.agentspaces.grails.GrailsAgentSpacesProperties
import ai.badmonkey.agentspaces.identity.PeerIdentity
import ai.badmonkey.agentspaces.spring.AgentSpacesLifecycle
import grails.core.GrailsApplication
import groovy.transform.CompileStatic
import org.springframework.beans.BeansException
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.config.BeanDefinition
import org.springframework.beans.factory.config.BeanFactoryPostProcessor
import org.springframework.beans.factory.config.BeanPostProcessor
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory
import org.springframework.beans.factory.support.AbstractBeanDefinition
import org.springframework.beans.factory.support.BeanDefinitionRegistry
import org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor
import org.springframework.beans.factory.support.GenericBeanDefinition
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.context.properties.bind.Binder
import org.springframework.context.ApplicationContext
import org.springframework.context.EnvironmentAware
import org.springframework.context.annotation.Bean
import org.springframework.core.env.Environment

import java.lang.reflect.Method
import java.time.InstantSource

/**
 * Spring Boot 4.2 auto-configuration for {@code agentspaces-grails-cards} (GL-D-01, GL-D-02, GL-D-11, GL-D-12).
 */
@AutoConfiguration(after = GrailsAgentSpacesAutoConfiguration)
@EnableConfigurationProperties(GrailsCardsProperties)
class GrailsCardsAutoConfiguration {

    /**
     * Marks every {@code *Card} artefact bean definition with {@code AUTOWIRE_BY_NAME} (service
     * semantics, GL-D-02) and registers one {@link CardClient} bean per
     * {@code grails.agentspaces.cards.clients} entry, refusing bean-name collisions naming both
     * beans (GL-D-12).
     */
    @Bean
    static CardBeansPostProcessor cardBeansPostProcessor() {
        new CardBeansPostProcessor()
    }

    /**
     * Injects each card artefact's {@link CardSettings} property from
     * {@code grails.agentspaces.cards.<name>.*} (GL-D-11).
     */
    @Bean
    static BeanPostProcessor cardSettingsBeanPostProcessor(Environment env) {
        new BeanPostProcessor() {
            @Override
            Object postProcessBeforeInitialization(Object bean, String beanName) throws BeansException {
                Class<?> clazz = bean.getClass()
                if (CardArtefactHandler.isCardClassName(clazz.name)) {
                    injectSettingsIfDeclared(bean, clazz, env)
                }
                bean
            }
        }
    }

    private static void injectSettingsIfDeclared(Object bean, Class<?> clazz, Environment env) {
        try {
            Method setter = clazz.getMethod('setSettings', CardSettings)
            Map<String, Object> meta = GrailsCardDeclarationReader.readStaticMap(clazz, 'card')
            String cardName = meta.get('name') != null
                    ? String.valueOf(meta.get('name')).trim()
                    : CardArtefactHandler.defaultSourceName(clazz)
            setter.invoke(bean, CardSettings.forCard(cardName, env))
        } catch (NoSuchMethodException ignored) {
            // Card does not declare a CardSettings property
        } catch (Throwable t) {
            throw new IllegalStateException("Failed to inject CardSettings into ${clazz.name}: ${t.message}", t)
        }
    }

    @Bean
    @ConditionalOnMissingBean
    CardRegistry cardRegistry(ApplicationContext applicationContext,
                              ObjectProvider<GrailsApplication> grailsAppProvider,
                              ObjectProvider<AgentSpaces> spacesProvider,
                              ObjectProvider<PeerIdentity> identityProvider,
                              ObjectProvider<AgentSpacesLifecycle> lifecycleProvider,
                              ObjectProvider<GrailsAgentSpacesProperties> grailsPropsProvider,
                              GrailsCardsProperties cardsProps,
                              ObjectProvider<InstantSource> clockProvider) {
        new CardRegistry(
                applicationContext,
                grailsAppProvider,
                spacesProvider,
                identityProvider,
                lifecycleProvider,
                grailsPropsProvider,
                cardsProps,
                clockProvider.getIfAvailable { InstantSource.system() }
        )
    }

    @CompileStatic
    static final class CardBeansPostProcessor implements BeanDefinitionRegistryPostProcessor, EnvironmentAware {

        private Environment environment

        @Override
        void setEnvironment(Environment environment) {
            this.environment = environment
        }

        @Override
        void postProcessBeanDefinitionRegistry(BeanDefinitionRegistry registry) throws BeansException {
            if (environment == null) {
                return
            }
            GrailsCardsProperties bound = Binder.get(environment)
                    .bind('grails.agentspaces.cards', GrailsCardsProperties)
                    .orElseGet { new GrailsCardsProperties() }
            if (bound.clients == null || bound.clients.isEmpty()) {
                return
            }
            for (GrailsCardsProperties.ClientConfig entry : bound.clients) {
                String beanName = GrailsCardsProperties.clientBeanName(entry.name)
                if (registry.containsBeanDefinition(beanName)) {
                    BeanDefinition existing = registry.getBeanDefinition(beanName)
                    throw new IllegalStateException(
                            "Card client '${entry.name}' wants bean name '${beanName}', which collides with existing bean " +
                            "'${beanName}' (${existing.beanClassName}); rename the card or client (GL-D-12)")
                }
                GenericBeanDefinition bd = new GenericBeanDefinition()
                bd.setBeanClass(CardClient)
                bd.getConstructorArgumentValues().addIndexedArgumentValue(0, entry.name.trim())
                bd.getConstructorArgumentValues().addIndexedArgumentValue(1, entry.group)
                bd.getConstructorArgumentValues().addIndexedArgumentValue(2, entry.issuer)
                bd.setAutowireMode(AbstractBeanDefinition.AUTOWIRE_CONSTRUCTOR)
                registry.registerBeanDefinition(beanName, bd)
            }
        }

        @Override
        void postProcessBeanFactory(ConfigurableListableBeanFactory beanFactory) throws BeansException {
            for (String name : beanFactory.beanDefinitionNames) {
                BeanDefinition bd = beanFactory.getBeanDefinition(name)
                if (bd instanceof AbstractBeanDefinition &&
                        CardArtefactHandler.isCardClassName(bd.beanClassName)) {
                    ((AbstractBeanDefinition) bd).setAutowireMode(AbstractBeanDefinition.AUTOWIRE_BY_NAME)
                }
            }
        }
    }
}
