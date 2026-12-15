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
import groovy.transform.CompileStatic
import org.springframework.beans.factory.ObjectProvider
import org.springframework.context.ApplicationContext
import org.springframework.context.ConfigurableApplicationContext

/**
 * Builds the Groovy {@link Binding} shared by {@code agentspaces-run} (GL-S-02) and the Grails
 * shell (GL-S-07).
 *
 * <p>Binds {@code space} (single-arg default group or two-arg group+space), {@code group},
 * {@code ctx}, {@code args}, and every application Spring bean by its bean name. Replaceable by
 * an application bean via {@code @ConditionalOnMissingBean} (Appendix B).
 */
@CompileStatic
class ScriptBindings {

    private final ObjectProvider<AgentSpaces> spacesProvider
    private final GrailsAgentSpacesProperties properties

    ScriptBindings(ObjectProvider<AgentSpaces> spacesProvider,
                   GrailsAgentSpacesProperties properties) {
        this.spacesProvider = spacesProvider
        this.properties = properties ?: new GrailsAgentSpacesProperties()
    }

    Binding createBinding(ApplicationContext ctx, List<String> scriptArgs = Collections.emptyList()) {
        Map<String, Object> vars = new LinkedHashMap<>()
        if (ctx != null) {
            Set<String> names = new LinkedHashSet<>(Arrays.asList(ctx.beanDefinitionNames))
            if (ctx instanceof ConfigurableApplicationContext) {
                names.addAll(Arrays.asList(((ConfigurableApplicationContext) ctx).beanFactory.singletonNames))
            }
            for (String beanName : names) {
                if (isSafeBeanVariable(beanName)) {
                    try {
                        if (!ctx.containsBeanDefinition(beanName) || !ctx.isPrototype(beanName)) {
                            vars.put(beanName, ctx.getBean(beanName))
                        }
                    } catch (Throwable ignored) {
                        // Skip factory/internal beans that cannot be resolved lazily
                    }
                }
            }
        }
        vars.put('ctx', ctx)
        vars.put('args', List.copyOf(scriptArgs ?: Collections.emptyList()))
        vars.put('space', { Object... params -> resolveSpace(params) })
        vars.put('group', { String groupName -> requireSpaces().group(groupName) })
        new Binding(vars)
    }

    Space resolveSpace(Object... params) {
        if (params == null || params.length == 0 || params.length > 2) {
            throw new IllegalArgumentException('space() takes (name) or (group, name)')
        }
        AgentSpaces facade = requireSpaces()
        if (params.length == 2) {
            return facade.group(String.valueOf(params[0])).space(String.valueOf(params[1]))
        }
        String spaceName = String.valueOf(params[0])
        String groupName = resolveDefaultGroup(facade)
        facade.group(groupName).space(spaceName)
    }

    private AgentSpaces requireSpaces() {
        AgentSpaces facade = spacesProvider.getIfAvailable()
        if (facade == null) {
            throw new IllegalStateException('AgentSpaces facade bean is not available in this ApplicationContext')
        }
        facade
    }

    private String resolveDefaultGroup(AgentSpaces facade) {
        String configured = properties.defaultGroup
        if (configured != null && !configured.isBlank()) {
            return configured.trim()
        }
        Set<String> names = facade.groupNames()
        if (names.size() == 1) {
            return names.iterator().next()
        }
        throw new IllegalStateException(
                "Cannot resolve default group for space(name): configured groups are ${names}; " +
                "set 'grails.agentspaces.default-group' or call space(group, name)")
    }

    private static boolean isSafeBeanVariable(String name) {
        if (name == null || name.isEmpty()) {
            return false
        }
        if (name in ['ctx', 'args', 'space', 'group']) {
            return false
        }
        if (!Character.isJavaIdentifierStart(name.charAt(0))) {
            return false
        }
        for (int i = 1; i < name.length(); i++) {
            if (!Character.isJavaIdentifierPart(name.charAt(i))) {
                return false
            }
        }
        true
    }
}
