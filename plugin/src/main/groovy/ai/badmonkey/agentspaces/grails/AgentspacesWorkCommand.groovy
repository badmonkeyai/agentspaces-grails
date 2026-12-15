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
import ai.badmonkey.agentspaces.spring.AgentSpacesLifecycle
import grails.boot.GrailsApp
import groovy.transform.CompileStatic
import org.apache.grails.core.cli.ApplicationCommand
import org.apache.grails.core.cli.ExecutionContext
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.boot.Banner
import org.springframework.boot.WebApplicationType
import org.springframework.context.ConfigurableApplicationContext

import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Grails 9 application command {@code agentspaces-work} (GL-K-01).
 *
 * <p>Starts or uses a non-web application context ({@code spring.main.web-application-type=none}),
 * waits until the AgentSpaces lifecycle has joined its groups, logs every bound agent and its
 * spaces, and blocks until {@code SIGTERM} or {@code SIGINT}, triggering {@link AgentDrain}
 * before the peer closes.
 */
@CompileStatic
class AgentspacesWorkCommand implements ApplicationCommand {

    private static final Logger LOG = LoggerFactory.getLogger(AgentspacesWorkCommand)

    private ConfigurableApplicationContext applicationContext
    private final Duration joinTimeout
    private final CountDownLatch stopSignal

    AgentspacesWorkCommand() {
        this(Duration.ofSeconds(30), new CountDownLatch(1))
    }

    AgentspacesWorkCommand(Duration joinTimeout, CountDownLatch stopSignal) {
        this.joinTimeout = joinTimeout ?: Duration.ofSeconds(30)
        this.stopSignal = stopSignal ?: new CountDownLatch(1)
    }

    @Override
    String getName() {
        'agentspaces-work'
    }

    @Override
    String getDescription() {
        'Runs this Grails application as an AgentSpaces worker process (no web tier) until SIGTERM/SIGINT.'
    }

    @Override
    ConfigurableApplicationContext getApplicationContext() {
        applicationContext
    }

    @Override
    void setApplicationContext(ConfigurableApplicationContext applicationContext) {
        this.applicationContext = applicationContext
    }

    /**
     * Launches a standalone non-web worker context for {@code applicationClass} with
     * {@code spring.main.web-application-type=none} and {@code grails.agentspaces.agents.enabled=true}.
     */
    static ConfigurableApplicationContext startWorkerContext(Class<?> applicationClass, Map<String, Object> extraProps = [:], String... args) {
        GrailsApp app = new GrailsApp(applicationClass)
        app.setWebApplicationType(WebApplicationType.NONE)
        app.setBannerMode(Banner.Mode.OFF)
        app.addInitializers({ ConfigurableApplicationContext ctx ->
            try {
                Class<?> interceptorType = Class.forName('org.springframework.web.servlet.HandlerInterceptor', false, ctx.classLoader)
                Object noop = java.lang.reflect.Proxy.newProxyInstance(
                        ctx.classLoader,
                        [interceptorType] as Class<?>[],
                        { proxy, method, mArgs -> method.returnType == boolean ? true : null } as java.lang.reflect.InvocationHandler
                )
                ctx.beanFactory.registerSingleton('agentspacesWorkerNoopHandlerInterceptor', noop)
            } catch (ClassNotFoundException ignored) {
                // Non-web application without Spring MVC on classpath
            }
        })
        Map<String, Object> defaults = new LinkedHashMap<>()
        defaults['spring.main.web-application-type'] = 'none'
        defaults['grails.agentspaces.agents.enabled'] = true
        if (extraProps != null) {
            defaults.putAll(extraProps)
        }
        app.setDefaultProperties(defaults)
        app.run(args ?: new String[0])
    }

    @Override
    boolean handle(ExecutionContext executionContext) {
        if (applicationContext == null) {
            LOG.error("agentspaces-work requires an active ApplicationContext")
            return false
        }
        runWorker(applicationContext, joinTimeout, stopSignal)
    }

    /**
     * Waits for group join within {@code timeout}, logs bound agents and their spaces, and blocks
     * until {@code signal} counts down or JVM shutdown fires.
     */
    static boolean runWorker(ConfigurableApplicationContext ctx, Duration timeout, CountDownLatch signal) {
        if (!awaitJoined(ctx, timeout)) {
            LOG.error("agentspaces-work timed out after {} waiting for AgentSpaces lifecycle join", timeout)
            return false
        }
        AgentSpaces spaces = ctx.getBeanProvider(AgentSpaces).getIfAvailable()
        AgentDrain drain = ctx.getBeanProvider(AgentDrain).getIfAvailable()
        Set<String> groups = spaces != null ? spaces.groupNames() : Collections.emptySet()
        List<AgentDrain.BoundAgentInfo> bound = drain != null ? drain.boundAgents() : Collections.emptyList()
        LOG.info("agentspaces-work ready: groups={}, boundAgents={}", groups, bound)

        Thread hook = new Thread({
            LOG.info("agentspaces-work received shutdown signal; draining agents...")
            signal.countDown()
        } as Runnable, 'agentspaces-work-shutdown')
        try {
            Runtime.runtime.addShutdownHook(hook)
        } catch (IllegalStateException ignored) {
            // Shutdown already in progress
            signal.countDown()
        }

        try {
            signal.await()
            return true
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt()
            return true
        } finally {
            try {
                Runtime.runtime.removeShutdownHook(hook)
            } catch (IllegalStateException ignored) {
            }
        }
    }

    private static boolean awaitJoined(ConfigurableApplicationContext ctx, Duration timeout) {
        long deadlineNanos = System.nanoTime() + timeout.toNanos()
        while (System.nanoTime() < deadlineNanos) {
            AgentSpacesLifecycle lifecycle = ctx.getBeanProvider(AgentSpacesLifecycle).getIfAvailable()
            AgentSpaces spaces = ctx.getBeanProvider(AgentSpaces).getIfAvailable()
            boolean running = lifecycle == null || lifecycle.isRunning()
            boolean hasGroups = spaces != null && !spaces.groupNames().isEmpty()
            if (running && hasGroups) {
                return true
            }
            try {
                TimeUnit.MILLISECONDS.sleep(50L)
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt()
                return false
            }
        }
        false
    }
}
