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

package org.kitodo.production.services.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

public class FilterServiceTest {

    @Test
    public void shouldKeepParenthesesInValuesOfDatabaseFields() {
        assertEquals(List.of("Maps (old)"), databaseValues("\"project:Maps (old)\""));
        assertEquals(List.of("Scan (color)"), databaseValues("\"step:Scan (color)\""));
        assertEquals(List.of("Lot (1)"), databaseValues("\"batch:Lot (1)\""));
        assertEquals(List.of("(old) Maps"), databaseValues("\"-project:(old) Maps\""));
    }

    @Test
    public void shouldKeepParenthesesInValuesOfDatabaseFieldsBeforeOtherFilters() {
        assertEquals(List.of("Maps (old)", "Scan"), databaseValues("\"project:Maps (old)\" step:Scan"));
        assertEquals(List.of("Maps (old)", "Maps (new)"),
            databaseValues("\"project:Maps (old)|project:Maps (new)\""));
    }

    @Test
    public void shouldNotSplitAtVerticalBarInParentheses() {
        assertEquals(List.of("Maps (old|new)"), databaseValues("\"project:Maps (old|new)\""));
    }

    @Test
    public void shouldRemoveGroupingParenthesesAroundFilters() {
        assertEquals(List.of("Maps", "Atlases"), databaseValues("\"(project:Maps)|(project:Atlases)\""));
    }

    @Test
    public void shouldRemoveParenthesesFromFulltextFiltersOnly() {
        List<UserSpecifiedFilter> filters = FilterService
                .parseFilters("\"(Berlin)\" \"process:(Map)\" \"project:Test (4)\"", true);
        assertEquals(3, filters.size());
        assertEquals(FilterService.parseFilters("Berlin", true).toString(), List.of(filters.get(0)).toString());
        assertEquals(FilterService.parseFilters("process:Map", true).toString(), List.of(filters.get(1)).toString());
        assertEquals("Test (4)", databaseValue(filters.get(2)));
    }

    private static List<String> databaseValues(String filter) {
        List<String> values = new ArrayList<>();
        for (UserSpecifiedFilter userSpecifiedFilter : FilterService.parseFilters(filter, true)) {
            values.add(databaseValue(userSpecifiedFilter));
        }
        return values;
    }

    private static String databaseValue(UserSpecifiedFilter userSpecifiedFilter) {
        DatabaseQueryPart databaseQueryPart = assertInstanceOf(DatabaseQueryPart.class, userSpecifiedFilter);
        Map<String, Object> parameters = new HashMap<>();
        databaseQueryPart.addParameters("value", parameters);
        return (String) parameters.get("value");
    }
}
