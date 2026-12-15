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
import ai.badmonkey.agentspaces.agent.annotation.CapabilityRef
import ai.badmonkey.agentspaces.agent.annotation.SpaceRef
import grails.core.ArtefactHandler
import grails.core.GrailsApplication
import grails.core.GrailsClass
import grails.plugins.Plugin
import grails.util.GrailsUtil
import groovy.transform.CompileStatic
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.BeanRegistrar
import org.springframework.beans.factory.BeanRegistry
import org.springframework.core.env.Environment

/**
 * Grails 9 plugin descriptor for AgentSpaces (GL-B-01, GL-B-02, GL-B-04, GL-A-01).
 *
 * <p>Registers {@code grails-app/agents/*Agent} artefacts via Spring Framework 7's
 * {@link BeanRegistrar} (no deprecated {@code doWithSpring}) with {@code containsBean} guards so
 * {@code spring.main.allow-bean-definition-overriding=false} holds cleanly.
 */
class AgentspacesGrailsPlugin extends Plugin {

    private static final Logger LOG = LoggerFactory.getLogger(AgentspacesGrailsPlugin)

    def grailsVersion = '9.0.0-M1 > *'
    def title = 'AgentSpaces Grails Plugin'
    def author = 'Bad Monkey, Inc.'
    def authorEmail = 'oss@badmonkey.ai'
    def description = 'Makes a Grails 9 application a first-class AgentSpaces peer over the Spring Boot starter and agentspaces-groovy.'
    def documentation = 'https://github.com/badmonkeyai/agentspaces'
    def license = 'APACHE'
    def profiles = ['web']
    def loadAfter = ['controllers', 'services', 'hibernate']
    def watchedResources = ['file:./grails-app/agents/**/*Agent.groovy']

    @Override
    List<ArtefactHandler> getArtefacts() {
        [new AgentArtefactHandler()]
    }

    /**
     * Verifies the host Grails version satisfies the Grails 9 baseline (GL-B-02).
     */
    static void requireGrails9(String version) {
        if (version == null || version.isBlank()) {
            return
        }
        String trimmed = version.trim()
        int dot = trimmed.indexOf('.')
        String majorPart = dot > 0 ? trimmed.substring(0, dot) : trimmed
        int major
        try {
            major = Integer.parseInt(majorPart)
        } catch (NumberFormatException ignored) {
            return
        }
        if (major < 9) {
            throw new IllegalStateException(
                    "agentspaces-grails requires Apache Grails 9 (Spring Boot 4.2 and Groovy 6), " +
                    "found Grails ${version}; see README#compatibility")
        }
    }

    @Override
    BeanRegistrar beanRegistrar() {
        requireGrails9(GrailsUtil.grailsVersion)
        new AgentBeanRegistrar(grailsApplication)
    }

    @CompileStatic
    static final class AgentBeanRegistrar implements BeanRegistrar {
        private final GrailsApplication app

        AgentBeanRegistrar(GrailsApplication app) {
            this.app = app
        }

        @Override
        void register(BeanRegistry registry, Environment env) {
            if (app == null) {
                return
            }
            for (GrailsClass artefact : app.getArtefacts(AgentArtefactHandler.TYPE)) {
                String beanName = artefact.propertyName
                Class<?> clazz = artefact.clazz
                if (!AgentBinder.isAgentType(clazz) && !AgentBinder.hasBindings(clazz)) {
                    LOG.warn("Agent artefact {} under grails-app/agents declares no @SpaceAgent or verb annotation; it will not bind to any space.", clazz.name)
                }
                if (!registry.containsBean(beanName)) {
                    registry.registerBean(beanName, clazz)
                }
            }
            warnOnWebFieldRefs(app)
        }
    }

    @CompileStatic
    private static void warnOnWebFieldRefs(GrailsApplication app) {
        for (String type : ['Controller', 'TagLib']) {
            GrailsClass[] artefacts = app.getArtefacts(type)
            if (artefacts == null) {
                continue
            }
            for (GrailsClass gc : artefacts) {
                for (Class<?> cur = gc.clazz; cur != null && cur != Object; cur = cur.superclass) {
                    for (java.lang.reflect.Field f : cur.declaredFields) {
                        if (f.isAnnotationPresent(SpaceRef) || f.isAnnotationPresent(CapabilityRef)) {
                            LOG.warn("{} {} declares @SpaceRef/@CapabilityRef on field '{}'; use SpaceAware (space('name')) in controllers and tag libraries instead (GL-A-09).",
                                    type, gc.clazz.name, f.name)
                        }
                    }
                }
            }
        }
    }

    @Override
    void onChange(Map<String, Object> event) {
        if (event?.source instanceof Class) {
            Class<?> reloaded = (Class<?>) event.source
            if (AgentArtefactHandler.isAgentClassName(reloaded.name)) {
                def ctx = applicationContext
                if (ctx != null && ctx.containsBean('agentReloader')) {
                    ctx.getBean('agentReloader', AgentReloader).reload(reloaded)
                }
            }
        }
    }
}
