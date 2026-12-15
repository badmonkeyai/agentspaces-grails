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

import grails.core.ArtefactHandlerAdapter
import org.codehaus.groovy.ast.ClassNode

import java.lang.reflect.Modifier

/**
 * Recognizes {@code grails-app/cards/*Card.groovy} classes as Grails {@code Card} artefacts (GL-D-02).
 */
class CardArtefactHandler extends ArtefactHandlerAdapter {

    static final String TYPE = 'Card'
    static final String SUFFIX = 'Card'

    CardArtefactHandler() {
        super(TYPE, GrailsCardClass, DefaultGrailsCardClass, SUFFIX, false)
    }

    @Override
    String getPluginName() {
        'agentspacesCards'
    }

    @Override
    boolean isArtefactClass(Class clazz) {
        if (clazz == null) {
            return false
        }
        int mods = clazz.modifiers
        if (Modifier.isAbstract(mods) || Modifier.isInterface(mods)) {
            return false
        }
        isCardClassName(clazz.name)
    }

    @Override
    protected boolean isValidArtefactClassNode(ClassNode classNode, int modifiers) {
        classNode != null && !Modifier.isAbstract(modifiers) && !Modifier.isInterface(modifiers) &&
                isCardClassName(classNode.name)
    }

    static boolean isCardClassName(String className) {
        if (className == null) {
            return false
        }
        int lastDot = className.lastIndexOf('.')
        String simple = lastDot >= 0 ? className.substring(lastDot + 1) : className
        simple.endsWith(SUFFIX) && simple.length() > SUFFIX.length()
    }

    /**
     * Derives the default kebab-case source name from a card class name (e.g. {@code StockCard} -> {@code stock},
     * {@code TableProfileCard} -> {@code table-profile}).
     */
    static String defaultSourceName(Class<?> clazz) {
        String simple = clazz.simpleName
        String stem = simple.endsWith(SUFFIX) && simple.length() > SUFFIX.length()
                ? simple.substring(0, simple.length() - SUFFIX.length())
                : simple
        StringBuilder sb = new StringBuilder()
        for (int i = 0; i < stem.length(); i++) {
            char c = stem.charAt(i)
            if (Character.isUpperCase(c) && i > 0) {
                sb.append('-')
            }
            sb.append(Character.toLowerCase(c))
        }
        sb.toString()
    }
}
