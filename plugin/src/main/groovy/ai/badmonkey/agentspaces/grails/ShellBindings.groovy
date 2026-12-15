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

import groovy.transform.CompileStatic
import org.springframework.context.ConfigurableApplicationContext

/**
 * Supplies the {@code agentspaces-run} script bindings ({@code space}, {@code group}, {@code ctx},
 * application beans by name, and {@code args}) to the Grails 9 JLine 4 interactive shell (GL-S-07).
 */
@CompileStatic
class ShellBindings {

    private final ScriptBindings scriptBindings
    private final ConfigurableApplicationContext applicationContext

    ShellBindings(ScriptBindings scriptBindings, ConfigurableApplicationContext applicationContext) {
        this.scriptBindings = scriptBindings
        this.applicationContext = applicationContext
    }

    /**
     * Creates a fresh Groovy {@link Binding} populated with AgentSpaces and application bean bindings.
     */
    Binding createBinding() {
        scriptBindings.createBinding(applicationContext, Collections.<String>emptyList())
    }

    /**
     * Applies all AgentSpaces bindings onto an existing Groovy shell {@link Binding}.
     */
    void applyTo(Binding target) {
        if (target == null) {
            return
        }
        Binding source = createBinding()
        Map<?, ?> vars = source.variables
        for (Map.Entry<?, ?> entry : vars.entrySet()) {
            target.setVariable(String.valueOf(entry.key), entry.value)
        }
    }
}
