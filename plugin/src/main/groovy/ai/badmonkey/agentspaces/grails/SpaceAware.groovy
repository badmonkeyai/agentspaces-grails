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
import grails.util.Holders
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.context.ApplicationContext
import org.springframework.web.context.request.RequestContextHolder

import java.lang.reflect.InvocationHandler
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap

/**
 * Trait injected into Grails controllers, services, tag libraries, and agent artefacts
 * (GL-W-01 to GL-W-04, GL-C-05).
 *
 * <p>Resolves the starter's {@link AgentSpaces} facade lazily so beans that never call
 * {@link #space} start no work and beans created before the peer joins do not fail. Because
 * {@code agentspaces-groovy} 0.8.0 loads natively on Grails 9's Groovy 6.0.1 runtime, the returned
 * {@link Space} directly supports {@code space('orders') << entry} and {@code where:} maps.
 */
trait SpaceAware {

    private transient volatile AgentSpaces _cachedAgentSpaces
    private transient volatile GrailsAgentSpacesProperties _cachedGrailsAgentSpacesProperties

    /**
     * Resolves a space in the default configured group (GL-W-01, GL-C-05).
     */
    Space space(String name) {
        Objects.requireNonNull(name, 'space name')
        AgentSpaces facade = resolveAgentSpaces()
        String groupName = resolveDefaultGroup(facade)
        wrapIfWebWarning(facade.group(groupName).space(name))
    }

    /**
     * Resolves a space in an explicit group (GL-W-01).
     */
    Space space(String groupName, String spaceName) {
        Objects.requireNonNull(groupName, 'group name')
        Objects.requireNonNull(spaceName, 'space name')
        wrapIfWebWarning(resolveAgentSpaces().group(groupName).space(spaceName))
    }

    /**
     * Resolves a joined group context by name (GL-W-01).
     */
    AgentSpaces.GroupContext group(String groupName) {
        Objects.requireNonNull(groupName, 'group name')
        resolveAgentSpaces().group(groupName)
    }

    private AgentSpaces resolveAgentSpaces() {
        AgentSpaces cached = _cachedAgentSpaces
        if (cached != null) {
            return cached
        }
        ApplicationContext ctx = resolveApplicationContext()
        if (ctx == null) {
            throw new IllegalStateException('No Spring ApplicationContext is active; cannot resolve AgentSpaces facade')
        }
        AgentSpaces found = ctx.getBean(AgentSpaces)
        _cachedAgentSpaces = found
        found
    }

    private GrailsAgentSpacesProperties resolveGrailsProperties() {
        GrailsAgentSpacesProperties cached = _cachedGrailsAgentSpacesProperties
        if (cached != null) {
            return cached
        }
        ApplicationContext ctx = resolveApplicationContext()
        if (ctx != null) {
            GrailsAgentSpacesProperties found = ctx.getBeanProvider(GrailsAgentSpacesProperties).getIfAvailable()
            if (found != null) {
                _cachedGrailsAgentSpacesProperties = found
                return found
            }
        }
        new GrailsAgentSpacesProperties()
    }

    private ApplicationContext resolveApplicationContext() {
        if (this.respondsTo('getApplicationContext')) {
            def ctx = this.invokeMethod('getApplicationContext', null)
            if (ctx instanceof ApplicationContext) {
                return (ApplicationContext) ctx
            }
        }
        try {
            return Holders.findApplicationContext()
        } catch (Throwable ignored) {
            return null
        }
    }

    private String resolveDefaultGroup(AgentSpaces facade) {
        String configured = resolveGrailsProperties()?.defaultGroup
        if (configured != null && !configured.isBlank()) {
            return configured.trim()
        }
        Set<String> names = facade.groupNames()
        if (names.size() == 1) {
            return names.iterator().next()
        }
        if (names.isEmpty()) {
            throw new IllegalStateException(
                    "No AgentSpaces group is configured; configure 'agentspaces.groups' or set 'grails.agentspaces.default-group'. See README#configuration")
        }
        throw new IllegalStateException(
                "Multiple AgentSpaces groups are configured (${names}); call space(group, name) or set 'grails.agentspaces.default-group'. See README#configuration")
    }

    private Space wrapIfWebWarning(Space delegate) {
        GrailsAgentSpacesProperties props = resolveGrailsProperties()
        if (props != null && !props.blockingWarning) {
            return delegate
        }
        String ownerName = this.getClass().name
        (Space) Proxy.newProxyInstance(
                Space.classLoader,
                [Space] as Class<?>[],
                new BlockingCallWarningHandler(delegate, ownerName)
        )
    }

    static final class BlockingCallWarningHandler implements InvocationHandler {
        private static final Logger LOG = LoggerFactory.getLogger(SpaceAware)
        static final Set<String> WARNED_CALL_SITES = ConcurrentHashMap.newKeySet()

        private final Space delegate
        private final String ownerName

        BlockingCallWarningHandler(Space delegate, String ownerName) {
            this.delegate = delegate
            this.ownerName = ownerName
        }

        @Override
        Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            if (isBlockingCall(method, args) && RequestContextHolder.getRequestAttributes() != null) {
                String site = "${ownerName}#${method.name}"
                if (WARNED_CALL_SITES.add(site)) {
                    LOG.warn(
                            "Blocking Space.{}() invoked on a servlet request thread from {}; " +
                            "move blocking takes/reads to an agent artefact or service to avoid holding servlet threads (GL-W-03).",
                            method.name, ownerName)
                }
            }
            try {
                return method.invoke(delegate, args)
            } catch (InvocationTargetException e) {
                throw e.targetException
            }
        }

        private static boolean isBlockingCall(Method method, Object[] args) {
            String n = method.name
            if (n == 'take' || n == 'takeAll') {
                return hasPositiveTimeout(args)
            }
            if (n == 'read' && args != null) {
                return hasPositiveTimeout(args)
            }
            false
        }

        private static boolean hasPositiveTimeout(Object[] args) {
            if (args == null) {
                return false
            }
            for (Object arg : args) {
                if (arg instanceof Duration && !((Duration) arg).isZero() && !((Duration) arg).isNegative()) {
                    return true
                }
            }
            false
        }
    }
}
