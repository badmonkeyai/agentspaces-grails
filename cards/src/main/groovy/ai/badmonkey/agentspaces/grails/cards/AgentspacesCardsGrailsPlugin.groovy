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

import ai.badmonkey.agentspaces.grails.AgentspacesGrailsPlugin
import grails.core.ArtefactHandler
import grails.core.GrailsApplication
import grails.core.GrailsClass
import grails.plugins.Plugin
import grails.util.GrailsUtil
import groovy.transform.CompileStatic
import org.springframework.beans.factory.BeanRegistrar
import org.springframework.beans.factory.BeanRegistry
import org.springframework.core.env.Environment

/**
 * Grails 9 plugin descriptor for {@code agentspaces-grails-cards} (GL-D-01, GL-D-02).
 *
 * <p>Registers {@code grails-app/cards/*Card.groovy} artefacts via Spring 7's {@link BeanRegistrar}.
 */
class AgentspacesCardsGrailsPlugin extends Plugin {

    def grailsVersion = '9.0.0-M1 > *'
    def title = 'AgentSpaces Grails Cards Plugin'
    def author = 'Bad Monkey, Inc.'
    def authorEmail = 'oss@badmonkey.ai'
    def description = 'Grails 9 card authoring and lifecycle plugin for AssetCards, ModelCards, AppCards, and CardClients.'
    def documentation = 'https://github.com/badmonkeyai/agentspaces'
    def license = 'APACHE'
    def profiles = ['web']
    def loadAfter = ['agentspaces', 'controllers', 'services', 'hibernate']
    def watchedResources = ['file:./grails-app/cards/**/*Card.groovy']

    @Override
    List<ArtefactHandler> getArtefacts() {
        [new CardArtefactHandler()]
    }

    @Override
    BeanRegistrar beanRegistrar() {
        AgentspacesGrailsPlugin.requireGrails9(GrailsUtil.grailsVersion)
        new CardBeanRegistrar(grailsApplication)
    }

    @CompileStatic
    static final class CardBeanRegistrar implements BeanRegistrar {
        private final GrailsApplication app

        CardBeanRegistrar(GrailsApplication app) {
            this.app = app
        }

        @Override
        void register(BeanRegistry registry, Environment env) {
            if (app == null) {
                return
            }
            for (GrailsClass artefact : app.getArtefacts(CardArtefactHandler.TYPE)) {
                String beanName = artefact.propertyName
                if (!registry.containsBean(beanName)) {
                    registry.registerBean(beanName, artefact.getClazz())
                }
            }
        }
    }

    @Override
    void onChange(Map<String, Object> event) {
        if (event?.source instanceof Class) {
            Class<?> reloaded = (Class<?>) event.source
            if (CardArtefactHandler.isCardClassName(reloaded.name)) {
                def ctx = applicationContext
                if (ctx != null && ctx.containsBean('cardRegistry')) {
                    String name = CardArtefactHandler.defaultSourceName(reloaded)
                    def bean = reloaded.getDeclaredConstructor().newInstance()
                    ctx.getBean('cardRegistry', CardRegistry).reloadCard(name, bean)
                }
            }
        }
    }
}
