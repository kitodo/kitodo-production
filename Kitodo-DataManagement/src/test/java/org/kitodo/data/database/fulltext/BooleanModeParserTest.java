/*
 * (c) Kitodo. Key to digital objects e. V. <contact@kitodo.org>
 *
 * This file is part of the Kitodo project.
 *
 * It is licensed under GNU General Public License version 3 or later.
 *
 * For the full copyright and license information, please read the
 * GPL3-License.txt file that was distributed with this source code.
 */

package org.kitodo.data.database.fulltext;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.kitodo.data.database.fulltext.BooleanModeNode.Operator.EXCLUDED;
import static org.kitodo.data.database.fulltext.BooleanModeNode.Operator.OPTIONAL;
import static org.kitodo.data.database.fulltext.BooleanModeNode.Operator.REQUIRED;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.kitodo.data.database.fulltext.BooleanModeNode.Clause;
import org.kitodo.data.database.fulltext.BooleanModeNode.Group;
import org.kitodo.data.database.fulltext.BooleanModeNode.Operator;
import org.kitodo.data.database.fulltext.BooleanModeNode.Term;

public class BooleanModeParserTest {

    @Test
    public void shouldParseSingleTerm() {
        Group expected = group(
            clause(OPTIONAL, new Term("berlin", false))
        );
        assertEquals(expected, BooleanModeParser.parse("berlin"));
    }

    @Test
    public void shouldParseOperatorsAndPrefixes() {
        Group expected = group(
            clause(REQUIRED, new Term("_berl", true)),
            clause(EXCLUDED, new Term("titledocmain_hamburg", false)),
            clause(OPTIONAL, new Term("__nilreb", true))
        );
        assertEquals(expected, BooleanModeParser.parse("+_berl* -titledocmain_hamburg __nilreb*"));
    }

    @Test
    public void shouldParseNestedGroups() {
        Group expected = group(
            clause(REQUIRED, group(
                clause(OPTIONAL, new Term("berlin", false)),
                clause(OPTIONAL, new Term("_berlin", true))
            )),
            clause(EXCLUDED, group(
                clause(REQUIRED, new Term("a1", false)),
                clause(REQUIRED, group(
                    clause(OPTIONAL, new Term("b2", false))
                ))
            ))
        );
        assertEquals(expected, BooleanModeParser.parse("+(berlin _berlin*) -(+a1 +(b2))"));
    }

    @Test
    public void shouldAcceptLettersAndNumbersOfAllScripts() {
        assertEquals(group(clause(OPTIONAL, new Term("köln²", false))), BooleanModeParser.parse("köln²"));
        assertEquals(group(clause(OPTIONAL, new Term("東京", false))), BooleanModeParser.parse("東京"));
        assertEquals(group(clause(OPTIONAL, new Term("किताब", false))), BooleanModeParser.parse("किताब"));
        assertEquals(group(clause(OPTIONAL, new Term("كِتَاب", true))), BooleanModeParser.parse("كِتَاب*"));
    }

    @Test
    public void shouldRejectEverythingElse() {
        for (String query : List.of("", " ", "berlin ", "a  b", "'berlin'", "\"berlin\"", "berlin'or'1", "a;b",
            "(berlin", "berlin)", "()", "+", "-", "*", "a**", "~a", ">a", "a@b", "a%", "+-a")) {
            assertThrows(IllegalArgumentException.class, () -> BooleanModeParser.parse(query), query);
        }
    }

    /**
     * Creates a clause of the expected parse tree.
     */
    private static Clause clause(Operator operator, BooleanModeNode node) {
        return new Clause(operator, node);
    }

    /**
     * Creates a group of the expected parse tree.
     */
    private static Group group(Clause... clauses) {
        return new Group(List.of(clauses));
    }
}
