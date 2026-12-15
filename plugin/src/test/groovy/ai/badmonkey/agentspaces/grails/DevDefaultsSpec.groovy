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

import org.springframework.boot.SpringApplication
import org.springframework.core.env.MapPropertySource
import org.springframework.core.env.StandardEnvironment
import spock.lang.Specification

/**
 * Verifies DevDefaults environment behavior (GL-C-03, GL-C-04, GL-Q-SEC-01).
 */
class DevDefaultsSpec extends Specification {

    def 'development applies dev-local and 127.0.0.1:7841 when unset (GL-C-03)'() {
        given:
        def env = new StandardEnvironment()
        env.propertySources.addFirst(new MapPropertySource('test', ['grails.env': 'development']))

        when:
        new DevDefaults().postProcessEnvironment(env, new SpringApplication())

        then:
        env.getProperty('agentspaces.security.profile') == 'dev-local'
        env.getProperty('agentspaces.bind') == '127.0.0.1:7841'
    }

    def 'test applies dev-local and ephemeral loopback port in test environment (GL-C-04)'() {
        given:
        def env = new StandardEnvironment()
        env.propertySources.addFirst(new MapPropertySource('test', ['grails.env': 'test']))

        when:
        new DevDefaults().postProcessEnvironment(env, new SpringApplication())

        then:
        env.getProperty('agentspaces.security.profile') == 'dev-local'
        String bind = env.getProperty('agentspaces.bind')
        bind ==~ /127\.0\.0\.1:\d+/
        Integer.parseInt(bind.substring('127.0.0.1:'.length())) > 0
    }

    def 'production contributes no dev-local or bind defaults (GL-C-03, GL-Q-SEC-01)'() {
        given:
        def env = new StandardEnvironment()
        env.propertySources.addFirst(new MapPropertySource('test', ['grails.env': 'production']))

        when:
        new DevDefaults().postProcessEnvironment(env, new SpringApplication())

        then:
        env.getProperty('agentspaces.security.profile') == null
        env.getProperty('agentspaces.bind') == null
        !env.propertySources.contains(DevDefaults.PROPERTY_SOURCE_NAME)
    }

    def 'explicit settings and dev-defaults=false override defaults'() {
        given:
        def env = new StandardEnvironment()
        env.propertySources.addFirst(new MapPropertySource('app', [
                'grails.env'                 : 'development',
                'agentspaces.security.profile': 'mtls',
                'agentspaces.bind'           : '127.0.0.1:9999'
        ]))

        when:
        new DevDefaults().postProcessEnvironment(env, new SpringApplication())

        then:
        env.getProperty('agentspaces.security.profile') == 'mtls'
        env.getProperty('agentspaces.bind') == '127.0.0.1:9999'

        when:
        def disabledEnv = new StandardEnvironment()
        disabledEnv.propertySources.addFirst(new MapPropertySource('app', [
                'grails.env'                  : 'development',
                'grails.agentspaces.dev-defaults': false
        ]))
        new DevDefaults().postProcessEnvironment(disabledEnv, new SpringApplication())

        then:
        disabledEnv.getProperty('agentspaces.security.profile') == null
        disabledEnv.getProperty('agentspaces.bind') == null
    }
}
