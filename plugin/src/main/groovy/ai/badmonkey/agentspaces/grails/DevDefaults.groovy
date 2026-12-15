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

import grails.util.Environment
import org.springframework.boot.EnvironmentPostProcessor
import org.springframework.boot.SpringApplication
import org.springframework.core.env.ConfigurableEnvironment
import org.springframework.core.env.MapPropertySource

/**
 * Applies safe development and test defaults when {@code agentspaces.security.profile} or
 * {@code agentspaces.bind} is unset (GL-C-03, GL-C-04, GL-Q-SEC-01).
 *
 * <p>In {@code production} this post-processor contributes nothing, so the starter's {@code mtls}
 * default always holds.
 */
class DevDefaults implements EnvironmentPostProcessor {

    static final String PROPERTY_SOURCE_NAME = 'grailsAgentSpacesDevDefaults'

    @Override
    void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        if (!environment.getProperty('grails.agentspaces.dev-defaults', Boolean, true)) {
            return
        }
        Environment grailsEnv = resolveEnvironment(environment)
        Map<String, Object> defaults = defaultsFor(grailsEnv, environment)
        if (!defaults.isEmpty()) {
            environment.propertySources.addLast(new MapPropertySource(PROPERTY_SOURCE_NAME, defaults))
        }
    }

    static Environment resolveEnvironment(ConfigurableEnvironment environment) {
        String explicit = environment.getProperty('grails.env')
        if (explicit != null && !explicit.isBlank()) {
            return Environment.getEnvironment(explicit) ?: Environment.current
        }
        for (String profile : environment.activeProfiles) {
            if ('production'.equalsIgnoreCase(profile) || 'prod'.equalsIgnoreCase(profile)) {
                return Environment.PRODUCTION
            }
            if ('test'.equalsIgnoreCase(profile)) {
                return Environment.TEST
            }
            if ('development'.equalsIgnoreCase(profile) || 'dev'.equalsIgnoreCase(profile)) {
                return Environment.DEVELOPMENT
            }
        }
        Environment.current
    }

    static Map<String, Object> defaultsFor(Environment env, ConfigurableEnvironment springEnv) {
        if (env == Environment.PRODUCTION) {
            return Collections.emptyMap()
        }
        Map<String, Object> out = new LinkedHashMap<>()
        if (env == Environment.DEVELOPMENT) {
            if (springEnv.getProperty('agentspaces.security.profile') == null) {
                out['agentspaces.security.profile'] = 'dev-local'
            }
            if (springEnv.getProperty('agentspaces.bind') == null) {
                out['agentspaces.bind'] = '127.0.0.1:7841'
            }
        } else if (env == Environment.TEST) {
            if (springEnv.getProperty('agentspaces.security.profile') == null) {
                out['agentspaces.security.profile'] = 'dev-local'
            }
            if (springEnv.getProperty('agentspaces.bind') == null) {
                out['agentspaces.bind'] = "127.0.0.1:${allocateEphemeralLoopbackPort()}".toString()
            }
        }
        out
    }

    private static int allocateEphemeralLoopbackPort() {
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            socket.reuseAddress = true
            return socket.localPort
        } catch (IOException ignored) {
            return 0
        }
    }
}
