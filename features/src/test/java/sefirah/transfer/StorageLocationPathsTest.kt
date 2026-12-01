package sefirah.transfer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StorageLocationPathsTest {
    @Test
    fun `maps primary download trees to recreatable relative paths`() {
        assertEquals("Download/sefirah", StorageLocationPaths.downloadRelativePath("primary:Download/sefirah"))
        assertEquals("Download/a/b", StorageLocationPaths.downloadRelativePath("primary:Download//a/b/"))
        assertEquals("Download", StorageLocationPaths.downloadRelativePath("primary:Download"))
    }

    @Test
    fun `rejects other volumes, directories and traversal`() {
        assertNull(StorageLocationPaths.downloadRelativePath("1234-ABCD:Download/sefirah"))
        assertNull(StorageLocationPaths.downloadRelativePath("primary:DCIM/sefirah"))
        assertNull(StorageLocationPaths.downloadRelativePath("primary:Downloads"))
        assertNull(StorageLocationPaths.downloadRelativePath("primary:Download/../DCIM"))
        assertNull(StorageLocationPaths.downloadRelativePath("Download/sefirah"))
        assertNull(StorageLocationPaths.downloadRelativePath("primary:"))
    }
}
