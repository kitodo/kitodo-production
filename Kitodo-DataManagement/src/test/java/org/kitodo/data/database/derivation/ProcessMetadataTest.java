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

package org.kitodo.data.database.derivation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

public class ProcessMetadataTest {

    private static final String META_XML = "<mets:mets><mets:dmdSec ID=\"DMDLOG_0000\"><mets:mdWrap MDTYPE=\"OTHER\">"
            + "<mets:xmlData><kitodo:kitodo xmlns:kitodo=\"http://meta.kitodo.org/v1/\">"
            + "<kitodo:metadata name=\"TitleDocMain\">M\u00fcller &amp; S\u00f6hne</kitodo:metadata>"
            + "<kitodo:metadata name=\"PlaceOfPublication\">Berlin</kitodo:metadata>"
            + "</kitodo:kitodo></mets:xmlData></mets:mdWrap></mets:dmdSec></mets:mets>";

    @Test
    public void shouldParseMetadataEntries() {
        assertTrue(ProcessMetadata.containsMetadata(META_XML));
        assertEquals(List.of(Map.entry("TitleDocMain", "M\u00fcller & S\u00f6hne"), Map.entry("PlaceOfPublication", "Berlin")),
            ProcessMetadata.parseMetadataEntries(META_XML));
    }

    @Test
    public void shouldFindNoMetadataEntriesInFileWithoutMetadata() {
        String metaXml = "<mets:mets><mets:structMap TYPE=\"LOGICAL\"/></mets:mets>";

        assertFalse(ProcessMetadata.containsMetadata(metaXml));
        assertEquals(List.of(), ProcessMetadata.parseMetadataEntries(metaXml));
    }

    @Test
    public void shouldReadMetaXmlContent(@TempDir Path dataDirectory) throws Exception {
        Path file = dataDirectory.resolve("meta.xml");
        Files.writeString(file, META_XML);

        List<String> warnings = new ArrayList<>();
        assertEquals(META_XML, ProcessMetadata.readTextTolerantOfInvalidEncoding(file, "meta.xml", warnings));
        assertEquals(List.of(), warnings);
    }

    @Test
    public void shouldReadFileThatIsNotValidUtf8WithWarning(@TempDir Path dataDirectory) throws Exception {
        Path file = dataDirectory.resolve("meta.xml");
        Files.write(file, "<label>K\u00f6ln am Rhein</label>".getBytes(StandardCharsets.ISO_8859_1));

        List<String> warnings = new ArrayList<>();
        assertEquals("<label>K\ufffdln am Rhein</label>",
            ProcessMetadata.readTextTolerantOfInvalidEncoding(file, "meta.xml", warnings));
        assertEquals(List.of("meta.xml is not valid UTF-8, invalid characters were replaced: " + file), warnings);
    }

    @Test
    public void shouldReadRulesetAgainAfterItCouldNotBeRead(@TempDir Path rulesetDirectory) throws Exception {
        // a directory in place of the file cannot be read, on every operating system
        Path file = rulesetDirectory.resolve("ruleset.xml");
        Files.createDirectory(file);
        FileTime mtime = Files.getLastModifiedTime(file);

        RulesetLabels unreadable = ProcessMetadata.getRulesetLabels(file);
        assertFalse(unreadable.readable());
        assertEquals(Map.of(), unreadable.labels());

        // becoming readable need not change the modification time, for example if permissions are corrected
        Files.delete(file);
        Files.writeString(file, "<ruleset><key id=\"TitleDocMain\"><label>Main title</label></key></ruleset>");
        Files.setLastModifiedTime(file, mtime);

        RulesetLabels readable = ProcessMetadata.getRulesetLabels(file);
        assertTrue(readable.readable());
        assertEquals(Map.of("titledocmain", Set.of("maintitle")), toSets(readable.labels()));
    }

    private static Map<String, Set<String>> toSets(Map<String, Collection<String>> labels) {
        Map<String, Set<String>> result = new HashMap<>();
        labels.forEach((key, values) -> result.put(key, Set.copyOf(values)));
        return result;
    }

    @Test
    public void shouldDecodeXmlEntities() {
        assertEquals("Müller & Söhne <1900> \"x\" 'y' é",
            ProcessMetadata.decodeXml("Müller &amp; Söhne &lt;1900&gt; &quot;x&quot; &apos;y&apos; &#233;"));
        assertEquals("&unknown; &#xZZ;", ProcessMetadata.decodeXml("&unknown; &#xZZ;"));
    }

    @Test
    public void shouldReturnModificationTimeOfExistingFile(@TempDir Path dataDirectory) throws Exception {
        Path file = Files.createDirectory(dataDirectory.resolve("1")).resolve("meta.xml");
        Files.writeString(file, "<mets/>");

        assertEquals(Files.getLastModifiedTime(file).toMillis(),
            ProcessMetadata.getModificationTimeOfFileInDirectory(file, dataDirectory));
    }

    @Test
    public void shouldTreatFileAsMissingIfDataDirectoryExists(@TempDir Path dataDirectory) throws Exception {
        // the data directory is empty
        assertNull(ProcessMetadata.getModificationTimeOfFileInDirectory(dataDirectory.resolve("1").resolve("meta.xml"),
            dataDirectory));
        Files.createDirectory(dataDirectory.resolve("1"));
        // neither the file nor the directory of the process exists
        assertNull(ProcessMetadata.getModificationTimeOfFileInDirectory(dataDirectory.resolve("2").resolve("meta.xml"),
            dataDirectory));
        // only the file does not exist
        assertNull(ProcessMetadata.getModificationTimeOfFileInDirectory(dataDirectory.resolve("1").resolve("meta.xml"),
            dataDirectory));
    }

    @Test
    public void shouldNotTreatFileAsMissingIfDataDirectoryDoesNotExist(@TempDir Path parent) {
        Path dataDirectory = parent.resolve("metadata");

        assertThrows(IOException.class, () -> ProcessMetadata
                .getModificationTimeOfFileInDirectory(dataDirectory.resolve("1").resolve("meta.xml"), dataDirectory));
    }
}
