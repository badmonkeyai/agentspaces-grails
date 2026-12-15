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
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.support.DefaultListableBeanFactory
import org.springframework.context.ConfigurableApplicationContext

import java.util.concurrent.ConcurrentHashMap

/**
 * Unbinds an old annotated artefact instance before binding its reloaded class in development
 * (GL-A-05, GL-A-07, GL-Q-REL-04).
 */
class AgentReloader {

    private static final Logger LOG = LoggerFactory.getLogger(AgentReloader)

    private final ObjectProvider<AgentSpaces> spacesProvider
    private final AgentDrain drain
    private final ConfigurableApplicationContext context
    private final Map<String, List<AgentBinder.Bound>> activeByName = new ConcurrentHashMap<>()
    private final Map<String, String> loaderByName = new ConcurrentHashMap<>()

    AgentReloader(ObjectProvider<AgentSpaces> spacesProvider, AgentDrain drain, ConfigurableApplicationContext context) {
        this.spacesProvider = spacesProvider
        this.drain = drain
        this.context = context
    }

    void recordInitial(String beanName, Class<?> beanClass, List<AgentBinder.Bound> handles) {
        activeByName[beanName] = new ArrayList<>(handles)
        loaderByName[beanName] = describeLoader(beanClass)
        drain.track(handles)
    }

    synchronized void reload(Class<?> reloadedClass) {
        String simple = reloadedClass.simpleName
        String beanName = Character.toLowerCase(simple.charAt(0)).toString() + simple.substring(1)
        String oldLoader = loaderByName.getOrDefault(beanName, 'none')
        String newLoader = describeLoader(reloadedClass)
        List<AgentBinder.Bound> previous = activeByName.remove(beanName)
        if (previous != null) {
            drain.untrack(previous)
            for (AgentBinder.Bound h : previous) {
                try {
                    h.close()
                } catch (Throwable t) {
                    LOG.warn("Error closing previous binding for '{}' during reload: {}", beanName, t.message)
                }
            }
        }
        AgentSpaces spaces = spacesProvider.getIfAvailable()
        if (spaces == null) {
            return
        }
        Object instance = context.autowireCapableBeanFactory.createBean(reloadedClass)
        if (context.beanFactory instanceof DefaultListableBeanFactory) {
            DefaultListableBeanFactory dlbf = (DefaultListableBeanFactory) context.beanFactory
            if (dlbf.containsSingleton(beanName)) {
                dlbf.destroySingleton(beanName)
            }
            dlbf.registerSingleton(beanName, instance)
        }
        if (AgentBinder.isAgentType(reloadedClass) || AgentBinder.hasBindings(reloadedClass)) {
            List<AgentBinder.Bound> fresh = spaces.bind(instance)
            activeByName[beanName] = new ArrayList<>(fresh)
            loaderByName[beanName] = newLoader
            drain.track(fresh)
            LOG.info("Reloaded agent '{}' (old loader: {}, new loader: {}, bindings: {})",
                    beanName, oldLoader, newLoader, fresh.size())
        }
    }

    int activeBindingCount(String beanName) {
        activeByName[beanName]?.size() ?: 0
    }

    private static String describeLoader(Class<?> clazz) {
        ClassLoader cl = clazz?.classLoader
        cl == null ? 'bootstrap' : "${cl.class.name}@${Integer.toHexString(System.identityHashCode(cl))}"
    }
}
