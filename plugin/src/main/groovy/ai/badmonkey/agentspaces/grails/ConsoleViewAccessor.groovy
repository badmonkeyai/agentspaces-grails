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

import ai.badmonkey.agentspaces.console.ConsoleView
import groovy.transform.CompileStatic
import org.springframework.beans.factory.ObjectProvider

/**
 * Seam bean supplying the optional {@link ConsoleView} to {@code AgentSpacesTagLib}
 * (Appendix B, GL-K-05, GL-Q-MNT-01). Applications may replace this bean via
 * {@code @ConditionalOnMissingBean}.
 */
@CompileStatic
class ConsoleViewAccessor {

    private final ObjectProvider<ConsoleView> consoleViewProvider

    ConsoleViewAccessor(ObjectProvider<ConsoleView> consoleViewProvider) {
        this.consoleViewProvider = consoleViewProvider
    }

    ConsoleView getConsoleView() {
        consoleViewProvider?.getIfAvailable()
    }
}
