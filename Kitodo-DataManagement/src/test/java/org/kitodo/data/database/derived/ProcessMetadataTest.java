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

package org.kitodo.data.database.derived;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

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

        assertEquals(META_XML, ProcessMetadata.readMetaXmlContent(file));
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
